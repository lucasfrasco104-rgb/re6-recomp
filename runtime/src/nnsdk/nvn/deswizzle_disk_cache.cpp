#include "nnsdk/nvn/deswizzle_disk_cache.h"

#include <dirent.h>
#include <pthread.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "nnsdk/ini.h"
#include "nnsdk/nvn/commands.h"  // pin_background_thread
#include "nnsdk/nvn/flags.h"
#include "nnsdk/nvn/nvn.h"

namespace nvn::deswizzle_disk {

namespace {

// Teto do disco (ver o .h): 512 MB. Fila de escrita: 64 MB à espera, como na ASTC.
constexpr size_t kDiskCacheCap = 512ull << 20;
constexpr size_t kWriteQueueCap = 64ull << 20;
constexpr uint32_t kFormatVersion = 1;

// Cabeçalho de 80 B por ficheiro, sempre little-endian (o telefone é ARM64 LE; o formato é só desta app,
// não se lê noutra arquitectura). Os campos estão ordenados para não haver padding (u64s primeiro). Tudo
// o que valida o conteúdo está aqui: a chave completa (para o nome curto do ficheiro poder colidir sem
// perigo), a versão do driver e o CRC32 do conteúdo.
struct Header {
    uint64_t hash;
    uint64_t size;   // bytes do conteúdo (== linear_size do nível)
    uint64_t zeros;  // trozos de 16 B a zero (detecção de ASTC inválida, como na caché em RAM)
    char magic[4];   // "DSWZ"
    uint32_t version;
    uint32_t driver_version;
    uint32_t reserved0;
    uint32_t width_blocks, height_blocks, depth, block_height_gobs, block_depth, row_gobs, bpb;
    uint32_t crc;  // CRC32 (zlib) do conteúdo
    uint32_t reserved1[2];
};
static_assert(sizeof(Header) == 80, "o cabeçalho é 80 B, sem padding");

std::string cache_dir() {
    static const std::string dir = [] {
        const char* app = getenv("NIER_INTERNO");
        const bool own = app && *app && !NVN_FLAG("deswizzle_disk_cache_in_data_folder");
        std::string d = (own ? std::string(app) : nnsdk::ini::data_dir()) + "/deswizzle_cache";
        mkdir(d.c_str(), 0755);
        return d;
    }();
    return dir;
}

// O nome do ficheiro é só um atalho: a mistura dos campos da chave (a mesma mistura de DeswizzleKeyHash em
// executor.cpp). Dois níveis diferentes podem, em teoria, dar o mesmo nome — a leitura verifica a chave
// completa do cabeçalho e descarta o ficheiro se não bater, por isso uma colisão só custa um acerto.
std::string file_name(const Key& key) {
    uint64_t h = key.hash;
    const auto mix = [&h](uint64_t v) { h ^= v + 0x9e3779b97f4a7c15ULL + (h << 6) + (h >> 2); };
    mix(key.width_blocks);
    mix(key.height_blocks);
    mix(key.depth);
    mix(key.block_height_gobs);
    mix(key.block_depth);
    mix(key.row_gobs);
    mix(key.bpb);
    char name[32];
    snprintf(name, sizeof name, "/%016llx.dsz", static_cast<unsigned long long>(h));
    return cache_dir() + name;
}

bool key_matches(const Header& hd, const Key& key) {
    return hd.hash == key.hash && hd.width_blocks == key.width_blocks && hd.height_blocks == key.height_blocks &&
           hd.depth == key.depth && hd.block_height_gobs == key.block_height_gobs && hd.block_depth == key.block_depth &&
           hd.row_gobs == key.row_gobs && hd.bpb == key.bpb;
}

// ---- Índice em RAM (para o teto e o LRU) ---------------------------------------------------------
// Só guarda o nome, o tamanho e a ordem de uso: a leitura não precisa dele (abre o ficheiro pelo nome e
// verifica o cabeçalho), por isso o hilo do envio nunca espera por um varrimento. O índice constrói-se uma
// vez, na primeira utilização, a partir do directório (readdir + stat: ficheiros de 16 KB–32 MB, centenas
// na prática). A ordem inicial vem do mtime (o mais antigo é o menos usado); depois, cada acerto e cada
// escrita passam o ficheiro para o fim.
struct IndexEntry {
    size_t size = 0;
    uint64_t seq = 0;  // maior = usado mais recentemente
};
std::mutex g_index_m;
std::map<std::string, IndexEntry> g_index;
size_t g_index_bytes = 0;
uint64_t g_seq = 0, g_evicted = 0, g_evicted_bytes = 0, g_dropped = 0, g_corrupt = 0;
std::once_flag g_index_once;
std::atomic<bool> g_index_built{false};  // stats() não varre o disco: sem uso, zeros

void build_index() {
    std::map<std::string, std::pair<size_t, long long>> found;  // nome -> (tamanho, mtime)
    DIR* dir = opendir(cache_dir().c_str());
    if (!dir) return;
    while (const dirent* e = readdir(dir)) {
        const std::string name = e->d_name;
        const std::string path = cache_dir() + "/" + name;
        if (name.size() > 4 && name.compare(name.size() - 4, 4, ".tmp") == 0) {
            unlink(path.c_str());  // escrita interrompida por um fecho anterior: lixo, não é um nível
            continue;
        }
        if (name.size() <= 4 || name.compare(name.size() - 4, 4, ".dsz") != 0) continue;
        struct stat st;
        if (stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size >= static_cast<off_t>(sizeof(Header)))
            found[name] = {static_cast<size_t>(st.st_size), static_cast<long long>(st.st_mtim.tv_sec)};
    }
    closedir(dir);
    // Os mais antigos primeiro: o LRU começa por aí.
    std::vector<std::pair<std::string, std::pair<size_t, long long>>> sorted(found.begin(), found.end());
    std::sort(sorted.begin(), sorted.end(),
              [](const auto& a, const auto& b) { return a.second.second < b.second.second; });
    std::lock_guard lock(g_index_m);
    for (const auto& [name, size_mtime] : sorted) {
        g_index[name] = IndexEntry{size_mtime.first, ++g_seq};
        g_index_bytes += size_mtime.first;
    }
    NVN_LOG("caché de deswizzle en disco: %zu ficheros, %llu MB (techo %llu MB) en %s\n", g_index.size(),
            static_cast<unsigned long long>(g_index_bytes >> 20),
            static_cast<unsigned long long>(kDiskCacheCap >> 20), cache_dir().c_str());
    g_index_built.store(true, std::memory_order_release);
}

void ensure_index() { std::call_once(g_index_once, build_index); }

// Apaga os menos usados até caber (só chamado pelo hilo de escrita, com o cerrojo do índice).
void evict_locked() {
    while (g_index_bytes > kDiskCacheCap && !g_index.empty()) {
        auto oldest = g_index.begin();
        for (auto it = g_index.begin(); it != g_index.end(); ++it)
            if (it->second.seq < oldest->second.seq) oldest = it;
        const std::string path = cache_dir() + "/" + oldest->first;
        const size_t size = oldest->second.size;
        g_index.erase(oldest);
        g_index_bytes -= size;
        g_evicted++;
        g_evicted_bytes += size;
        unlink(path.c_str());  // se falhar, o ficheiro já lá não está: o índice é que conta
    }
}

// ---- Escritor em 2.º plano ----------------------------------------------------------------------
// Um hilo só, prioridade mínima e nos núcleos lentos (como o da ASTC): escrever na memória interna não
// pode roubar tempo ao jogo. Cada trabalho é um nível inteiro copiado; a escrita é ficheiro temporário +
// rename (um corte deixa o ficheiro de antes inteiro) e o índice só é actualizado depois do rename.
struct Job {
    Key key;
    uint32_t driver_version = 0;
    std::vector<uint8_t> bytes;
    size_t zeros = 0;
};
std::mutex g_write_m;
std::condition_variable g_write_cv;
std::deque<Job> g_writes;
size_t g_write_bytes = 0;

void writer() {
    pthread_setname_np(pthread_self(), "DeswizzleDisco");
    setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), 19);
    nvn::pin_background_thread();  // núcleos pequenos (escreve no disco, quase sempre dormido)
    for (;;) {
        Job job;
        {
            std::unique_lock lock(g_write_m);
            g_write_cv.wait(lock, [] { return !g_writes.empty(); });
            job = std::move(g_writes.front());
            g_writes.pop_front();
            g_write_bytes -= job.bytes.size();
        }
        const std::string path = file_name(job.key), tmp = path + ".tmp";
        bool ok = false;
        if (FILE* f = fopen(tmp.c_str(), "wb")) {
            Header hd{};
            memcpy(hd.magic, "DSWZ", 4);
            hd.version = kFormatVersion;
            hd.driver_version = job.driver_version;
            hd.hash = job.key.hash;
            hd.width_blocks = job.key.width_blocks;
            hd.height_blocks = job.key.height_blocks;
            hd.depth = job.key.depth;
            hd.block_height_gobs = job.key.block_height_gobs;
            hd.block_depth = job.key.block_depth;
            hd.row_gobs = job.key.row_gobs;
            hd.bpb = job.key.bpb;
            hd.size = job.bytes.size();
            hd.zeros = job.zeros;
            hd.crc = static_cast<uint32_t>(crc32(0, job.bytes.data(), static_cast<uInt>(job.bytes.size())));
            ok = fwrite(&hd, 1, sizeof hd, f) == sizeof hd &&
                 fwrite(job.bytes.data(), 1, job.bytes.size(), f) == job.bytes.size();
            ok = fclose(f) == 0 && ok;
        }
        if (ok) ok = rename(tmp.c_str(), path.c_str()) == 0;
        if (!ok) unlink(tmp.c_str());
        if (!ok) continue;  // não se guardou: o nível deswizzleia-se outra vez quando for preciso
        // Índice + teto (aqui, não no hilo do envio).
        std::lock_guard lock(g_index_m);
        const std::string name = path.substr(path.find_last_of('/') + 1);
        struct stat st;
        const size_t on_disk = stat(path.c_str(), &st) == 0 ? static_cast<size_t>(st.st_size) : sizeof(Header) + job.bytes.size();
        if (auto it = g_index.find(name); it != g_index.end()) g_index_bytes -= it->second.size;  // colisão de nome
        g_index[name] = IndexEntry{on_disk, ++g_seq};
        g_index_bytes += on_disk;
        evict_locked();
    }
}

}  // namespace

bool load(const Key& key, uint32_t driver_version, size_t size, std::vector<uint8_t>& out, size_t& zeros) {
    ensure_index();
    const std::string path = file_name(key);
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;  // não está lá: falhanço normal, o nível deswizzleia-se
    Header hd{};
    bool ok = fread(&hd, 1, sizeof hd, f) == sizeof hd;
    // Qualquer desacordo descarta o ficheiro: nunca se entrega um nível de outro driver, de outra chave,
    // de outro formato ou com o conteúdo danificado.
    ok = ok && memcmp(hd.magic, "DSWZ", 4) == 0 && hd.version == kFormatVersion &&
         hd.driver_version == driver_version && key_matches(hd, key) && hd.size == size;
    if (ok) {
        struct stat st;
        ok = fstat(fileno(f), &st) == 0 && static_cast<size_t>(st.st_size) == sizeof(Header) + size;
    }
    if (ok) {
        out.resize(size);
        ok = fread(out.data(), 1, size, f) == size &&
             static_cast<uint32_t>(crc32(0, out.data(), static_cast<uInt>(size))) == hd.crc;
    }
    fclose(f);
    if (!ok) {
        unlink(path.c_str());  // estragado ou de outro driver: não voltar a tentar
        {
            std::lock_guard lock(g_index_m);
            if (auto it = g_index.find(path.substr(path.find_last_of('/') + 1)); it != g_index.end()) {
                g_index_bytes -= it->second.size;
                g_index.erase(it);
            }
            g_corrupt++;
        }
        return false;
    }
    zeros = static_cast<size_t>(hd.zeros);
    {
        std::lock_guard lock(g_index_m);  // usado agora: passa para o fim do LRU
        if (auto it = g_index.find(path.substr(path.find_last_of('/') + 1)); it != g_index.end())
            it->second.seq = ++g_seq;
    }
    return true;
}

void store(const Key& key, uint32_t driver_version, const uint8_t* bytes, size_t size, size_t zeros) {
    if (!bytes || !size) return;
    ensure_index();
    static std::once_flag started;
    std::call_once(started, [] { std::thread(writer).detach(); });  // vive enquanto o processo
    bool queued = false;
    {
        std::lock_guard lock(g_write_m);
        if (g_write_bytes + size <= kWriteQueueCap) {
            Job job;
            job.key = key;
            job.driver_version = driver_version;
            job.bytes.assign(bytes, bytes + size);
            job.zeros = zeros;
            g_writes.push_back(std::move(job));
            g_write_bytes += size;
            queued = true;
        }
    }
    if (!queued) {
        std::lock_guard lock(g_index_m);  // fila cheia: o nível fica por guardar desta vez, o jogo não espera
        g_dropped++;
        return;
    }
    g_write_cv.notify_one();
}

Stats stats() {
    if (!g_index_built.load(std::memory_order_acquire)) return Stats{};  // nunca usado: sem varrimento
    std::lock_guard lock(g_index_m);
    return Stats{g_index.size(), g_index_bytes, g_evicted, g_evicted_bytes, g_dropped, g_corrupt};
}

}  // namespace nvn::deswizzle_disk
