#pragma once
// Caché de deswizzle em disco (2026-12-06): o resultado do deswizzle de CPU de um nível, guardado entre sessões.
//
// O deswizzle de CPU de um nível depende só dos seus bytes e da sua disposição (o mesmo facto em que assenta a caché
// em RAM de executor.cpp, P1-2) — por isso o resultado é reutilizável entre arranques: a chave aqui é a mesma
// DeswizzleKey da RAM (hash do conteúdo-fonte + width_blocks/height_blocks/depth/block_height_gobs/block_depth/
// row_gobs/bpb) mais a versão do driver, guardada no cabeçalho de cada ficheiro. A invalidação por versão do driver
// reaproveita a ideia da #82 (driver_pipeline_cache.cpp: pipelines_driver.txt): um ficheiro guardado por outro
// driver é descartado na leitura, sem tocar nos outros. (O deswizzle em si é matemática pura da CPU e não depende
// do driver; a versão está aqui como cinturão e tirantes, como nas pipelines — o preço é reconstruir a caché
// quando o driver muda, o que é o lado seguro.)
//
// Um ficheiro por nível: o cabeçalho (80 B) leva a chave completa, o tamanho, os zeros (para a detecção de ASTC
// inválida) e o CRC32 do conteúdo; a leitura verifica tudo e qualquer erro — ficheiro curto, cabeçalho errado,
// driver diferente, CRC errado — descarta o ficheiro e devolve "falhanço", sem nunca entregar bytes maus ao jogo.
// A escrita é em 2.º plano (um hilo próprio, como o da ASTC em astc.cpp): o envio nunca espera pelo disco. A
// leitura é no hilo do envio, mas só quando a RAM falhou, e substitui um deswizzle de CPU dos mesmos bytes —
// que custa mais do que ler o ficheiro.
//
// Teto: 512 MB, LRU (o mesmo teto que a #82 pôs às pipelines: pipelines.bin cresceu para 67 MB numa sessão e
// 512 MB foi o teto aceite; um nível deswizzleado tem 16 KB–32 MB e uma área inteira anda nas centenas de MB, por
// isso 512 MB guarda ~2 áreas sem pôr em risco o armazenamento do telefone). Passado o teto, os ficheiros menos
// usados são apagados.
//
// Onde: na pasta própria da app (NIER_INTERNO, sem a camada FUSE do armazenamento partilhado — a mesma decisão
// da caché ASTC em astc.cpp, pelo mesmo motivo: um nível é um ficheiro e cada abertura na SD/FUSE custa tempo),
// ou <dados>/deswizzle_cache quando não há pasta própria. <dados>/deswizzle_disk_cache_in_data_folder força
// a pasta de dados (para depurar/copiar, como astc_cache_in_data_folder).
//
// Kill-switch: <dados>/no_deswizzle_disk_cache (ficheiro vazio) ou `no_deswizzle_disk_cache = 1` no mhr.ini
// (NVN_FLAG, como no_deswizzle_cache) desliga só o disco; o comportamento volta a ser o da #83. Por omissão
// está LIGADO: todos os erros degradam para falhanço silencioso e a escrita nunca bloqueia o jogo.

#include <cstddef>
#include <cstdint>
#include <vector>

namespace nvn::deswizzle_disk {

// A mesma chave da caché em RAM (executor.cpp: DeswizzleKey), sem depender dela.
struct Key {
    uint64_t hash = 0;
    uint32_t width_blocks = 0, height_blocks = 0, depth = 0, block_height_gobs = 0, block_depth = 0, row_gobs = 0,
             bpb = 0;
};

// Lê o nível do disco para `out` (fica com `size` bytes) e `zeros`. true: acerto verificado (chave, versão do
// driver, tamanho e CRC). false: não está lá, está estragado ou é de outro driver — nesse caso o ficheiro é
// apagado (para não voltar a tentar) e o chamador segue o caminho normal (deswizzle de CPU / GPU).
bool load(const Key& key, uint32_t driver_version, size_t size, std::vector<uint8_t>& out, size_t& zeros);

// Guarda o nível em 2.º plano (faz-se uma cópia aqui; o chamador pode reutilizar o seu buffer). Se a fila de
// escrita estiver cheia (64 MB à espera, como na ASTC), o nível fica por guardar desta vez — nunca bloqueia.
void store(const Key& key, uint32_t driver_version, const uint8_t* bytes, size_t size, size_t zeros);

struct Stats {
    size_t files = 0;              // ficheiros no disco (a seguir ao último varrimento/escrita)
    size_t bytes = 0;              // bytes que ocupam (cabeçalho incluído)
    uint64_t evicted = 0;          // ficheiros apagados por passar o teto
    uint64_t evicted_bytes = 0;    // bytes desses
    uint64_t dropped = 0;          // níveis não guardados por a fila de escrita estar cheia
    uint64_t corrupt = 0;          // ficheiros descartados na leitura (estragados / outro driver)
};

Stats stats();

}  // namespace nvn::deswizzle_disk
