// HUD de rendimiento (ver hud.h). Todo en el hilo que presenta: sin locks.

#include "nnsdk/nvn/hud.h"

#include <fcntl.h>
#include <unistd.h>

#include <atomic>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <string>
#include <vector>

#include "nnsdk/host.h"
#include "nnsdk/nvn/commands.h"
#include "nnsdk/nvn/flags.h"
#include "nnsdk/nvn/nvn.h"
#include "nnsdk/nvn/present_rotate.h"
#include "nnsdk/runtime.h"
#include "nnsdk/ini.h"

namespace nvn::hud {
struct Buffer {
    VkDevice device;
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    void* data = nullptr;
    VkDeviceSize size;
    ~Buffer() {
        if (data) vkUnmapMemory(device, memory);
        if (buffer) vkDestroyBuffer(device, buffer, nullptr);
        if (memory) vkFreeMemory(device, memory, nullptr);
    }
};
namespace {

uint32_t find_memory(uint32_t bits, VkMemoryPropertyFlags props) {
    const VkPhysicalDeviceMemoryProperties& m = vk()->memory;
    for (uint32_t k = 0; k < m.memoryTypeCount; k++)
        if ((bits & (1u << k)) && (m.memoryTypes[k].propertyFlags & props) == props) return k;
    return UINT32_MAX;
}

constexpr uint32_t kW = 96, kH = 56;        // en píxeles del swapchain: solo el número, más grande que antes
// Dónde va el HUD: arriba, a la derecha del botón táctil L, con aire por encima de la pestaña (kHudTop).
// El botón L (Controls: centro a 0,17 del ancho, medio ancho 0,075 del alto) y el MINUS (0,40 del ancho,
// medio ancho 0,042 del alto) dejan libre una franja arriba; el panel vive ahí, y sus pastillas fluyen en
// filas que caben en esa franja (draw_stats). La ventana del juego está corrida a la derecha por el recorte
// de la cámara (en el teléfono de Eai, ~109 px), así que en píxeles de la ventana los botones están más a la
// izquierda de lo que sus fracciones dicen: el -90 del origen y el -65 del borde derecho son esa corrección.
// Sin recorte, el panel quedaría ~90 px más a la izquierda de lo ideal (puede rozar el botón L, que se dibuja
// encima y sigue funcionando).
constexpr int kHudTop = 17;  // la copia empieza 17 px abajo del borde: la pestaña respira, no se corta
constexpr int kStatsPad = 14;
// El buffer del panel: cabe un panel de hasta 768 de ancho y 384 de alto (las pastillas en varias filas).
constexpr uint32_t kStatsW = 768, kStatsH = 384;
// El origen del panel y lo ancho que puede ser una fila de pastillas, en píxeles de la ventana.
void hud_geom(VkExtent2D extent, int* ox, int* max_row_w) {
    const int w = static_cast<int>(extent.width), h = static_cast<int>(extent.height);
    *ox = std::max(8, w * 17 / 100 + h * 75 / 1000 - 90 + 12);
    const int max_right = w * 40 / 100 - h * 42 / 1000 - 65 - 12;
    *max_row_w = std::max(120, max_right - *ox - 2 * kStatsPad);
}
std::atomic<int> g_building{0};  // pipelines in the background threads (shader_queued / shader_done)
// El panel de ajustes (ver hud.h): un cajón que sale del borde derecho, de un tercio del ancho de la pantalla y toda su
// altura, con una fila por ajuste.
constexpr int64_t kPanelSlideNs = 180'000'000;    // lo que tarda en salir o esconderse
constexpr int64_t kPanelIdleNs = 8'000'000'000;   // sin tocarlo, se esconde solo
constexpr int kPanelHeader = 150, kPanelRow = 132;  // alto de la cabecera y de cada fila, en píxeles

// Fuente de 5x7: cada fila, 5 bits (el alto a la izquierda).
struct Glyph {
    char c;
    uint8_t rows[7];
};
constexpr Glyph kFont[] = {
    {'0', {0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E}}, {'1', {0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E}},
    {'2', {0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F}}, {'3', {0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E}},
    {'4', {0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02}}, {'5', {0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E}},
    {'6', {0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E}}, {'7', {0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08}},
    {'8', {0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E}}, {'9', {0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C}},
    {'.', {0x00, 0x00, 0x00, 0x00, 0x00, 0x0C, 0x0C}}, {'%', {0x18, 0x19, 0x02, 0x04, 0x08, 0x13, 0x03}},
    {'F', {0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10}}, {'P', {0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10}},
    {'S', {0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E}}, {'R', {0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11}},
    {'E', {0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F}}, {'A', {0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11}},
    {'L', {0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F}}, {'G', {0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F}},
    {'M', {0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11}}, {'/', {0x01, 0x01, 0x02, 0x04, 0x08, 0x10, 0x10}},
    {'-', {0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00}}, {':', {0x00, 0x0C, 0x0C, 0x00, 0x0C, 0x0C, 0x00}},
    {'O', {0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E}}, {'N', {0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11}},
    {'B', {0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E}}, {'C', {0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E}},
    {'D', {0x1E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x1E}}, {'H', {0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11}},
    {'I', {0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E}}, {'J', {0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C}},
    {'K', {0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11}}, {'Q', {0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D}},
    {'T', {0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04}}, {'U', {0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E}},
    {'V', {0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04}}, {'W', {0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A}},
    {'X', {0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11}}, {'Y', {0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04}},
    {'Z', {0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F}},
    {',', {0x00, 0x00, 0x00, 0x00, 0x00, 0x0C, 0x04}}, {'x', {0x00, 0x00, 0x11, 0x0A, 0x04, 0x0A, 0x11}},
};

struct Rgba {
    uint8_t r, g, b, a;
};
constexpr Rgba kBack{12, 12, 14, 255};
constexpr Rgba kGood{80, 210, 110, 255}, kWarn{235, 195, 60, 255}, kBad{235, 80, 70, 255};
constexpr Rgba kEdge{58, 58, 66, 255}, kText{232, 232, 238, 255}, kOff{74, 74, 84, 255}, kKnob{240, 240, 244, 255};
constexpr Rgba kDim{150, 150, 160, 255}, kLine{34, 34, 40, 255};

// THEME — todos los colores del panel de rendimiento, en un solo sitio. La estética es "Neon Biohazard"
// (la aprobada por Eai, 2026-12-05): cristal casi negro, esquinas cortadas en ángulo, borde fino con degradado
// del morado grafiti al cian hielo, pastillas con el nombre en cian y el valor en blanco.
// El panel se copia opaco sobre el swapchain (vkCmdCopyBufferToImage, sin mezcla alfa), así que estos son los
// valores RGB finales en pantalla: ni el cristal es translúcido de verdad ni hay brillo/bloom, por más que el
// mockup lo parezca. Cambiar de paleta es cambiar una línea por color, aquí, sin tocar el dibujo.
// (El cajón lateral de ajustes sigue usando kBack/kEdge/kText/kGood: no es este panel.)
constexpr Rgba kHudBack{10, 12, 20, 255};        // fondo del panel: casi negro, con un punto de azul
constexpr Rgba kHudChip{16, 20, 32, 255};        // fondo de cada pastilla: un poco más claro que el panel
constexpr Rgba kHudGradA{168, 85, 247, 255};     // degradado del borde: morado grafiti (abajo a la izquierda)
constexpr Rgba kHudGradB{64, 224, 255, 255};     // degradado del borde: cian hielo (arriba a la derecha)
constexpr Rgba kHudFps{235, 245, 255, 255};      // el número de FPS cuando va a su ritmo: blanco hielo
constexpr Rgba kHudFpsLabel{64, 224, 255, 255};  // "FPS" junto al número, y el nombre de cada pastilla
constexpr Rgba kHudTabText{216, 130, 250, 255};  // la pestaña "NEON BIOHAZARD": rosa morado
constexpr Rgba kHudText = kText;   // los valores de las pastillas, en blanco
constexpr Rgba kHudDim = kDim;     // valores que no se pueden leer, o en reposo
constexpr Rgba kHudWarn = kWarn;   // ámbar: va corto, o un valor al límite
constexpr Rgba kHudBad = kBad;     // rojo: va mal, o un valor crítico

// Los textos del panel, en español si el sistema está en español y en inglés si no.
bool spanish() {
#ifdef __ANDROID__
    char value[PROP_VALUE_MAX] = "";
    if (__system_property_get("persist.sys.locale", value) <= 0) __system_property_get("ro.product.locale", value);
    return value[0] == 'e' && value[1] == 's';
#else
    return true;
#endif
}

// El último toque de la pantalla, como lo deja el loader en NnsdkInput (host.h).
struct Touch {
    uint32_t serial = 0, state = 0;  // state: 1 posado, 0 levantado, 2 cancelado
    int sx = 0, sy = 0, x = 0, y = 0;  // dónde se posó y por dónde va (o dónde se levantó), en píxeles de la ventana
};
bool read_touch(Touch* t) {
    NnsdkInput* in = nnsdk::host().input;
    if (!in) return false;
    t->serial = in->touch_serial.load(std::memory_order_acquire);
    t->state = in->touch_state.load(std::memory_order_acquire);
    const uint64_t start = in->touch_start.load(std::memory_order_acquire), last = in->touch_last.load(std::memory_order_acquire);
    t->sx = static_cast<int32_t>(start & 0xffffffffu), t->sy = static_cast<int32_t>(start >> 32);
    t->x = static_cast<int32_t>(last & 0xffffffffu), t->y = static_cast<int32_t>(last >> 32);
    return t->serial == in->touch_serial.load(std::memory_order_acquire);  // si cambió a medias, al frame siguiente
}

class Hud {
public:
    void real_frame(int64_t now) {
        if (last_real_ && now > last_real_) {
            intervals_.push_back((now - last_real_) / 1e6);
            if (intervals_.size() > 300) intervals_.pop_front();
        }
        last_real_ = now;
        reals_.push_back(now);
        trim(reals_, now);
        trim(generated_, now);  // (with frame generation off none are added: the old ones go here)
    }
    void generated_frame() {
        generated_.push_back(last_real_);
        trim(generated_, last_real_);
    }
    void record(Uploads& uploads, VkCommandBuffer cmd, VkImage image, VkExtent2D extent, VkFormat format) {
        uploads.panel.reset();
        // The counter shows with fps_on in mhr.ini (live, as always), or from the panel, which writes that same line: the
        // choice also holds the next time the game opens. Off by default (RE6: the user's call, 2026-11-26; it was
        // no_fps, on unless that said 1).
        if (const bool file = !NVN_FLAG("fps_on"); !flag_seen_ || file != flag_) flag_seen_ = true, flag_ = hidden_ = file;
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        gestures(extent, now);
        if (failed_) return;
        const bool bgra = format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB;
        if (!bgra && format != VK_FORMAT_R8G8B8A8_UNORM && format != VK_FORMAT_R8G8B8A8_SRGB) return;
        const bool stats = !NVN_FLAG("no_hud_frametime") || !NVN_FLAG("no_hud_cpu") || !NVN_FLAG("no_hud_gpu") || !NVN_FLAG("no_hud_ram") ||
                           !NVN_FLAG("no_hud_heat") || !NVN_FLAG("no_hud_shaders");
        // Dónde va el panel en esta ventana (a la derecha del botón L; ver hud_geom).
        int ox = 0, max_row_w = 0;
        hud_geom(extent, &ox, &max_row_w);
        if (!hidden_ && stats) {
            if (extent.width >= static_cast<uint32_t>(ox) + kStatsW && extent.height >= kHudTop + kStatsH &&
                reserve(uploads.counter, kStatsW, kStatsH)) {
                sample(now);
                Buffer& b = *uploads.counter;
                uint32_t bw = 0, bh = 0;
                draw_stats(canvas(b, kStatsW, kStatsH), bgra, max_row_w, &bw, &bh);
                VkBufferImageCopy region{};
                region.bufferRowLength = kStatsW;
                region.bufferImageHeight = kStatsH;
                region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                region.imageOffset = {ox, kHudTop, 0};
                region.imageExtent = {bw, bh, 1};
                overlay_copy(cmd, b, image, region, kStatsW, kStatsH, true);
            }
        } else if (!hidden_ && extent.width >= static_cast<uint32_t>(ox) + kW && extent.height >= kHudTop + kH &&
                   reserve(uploads.counter, kW, kH)) {
            Buffer& b = *uploads.counter;
            draw(canvas(b, kW, kH), bgra);
            VkBufferImageCopy region{};
            region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            region.imageOffset = {ox, kHudTop, 0};
            region.imageExtent = {kW, kH, 1};
            overlay_copy(cmd, b, image, region, kW, kH, true);
        }
        record_panel(uploads, cmd, image, extent, bgra, now);
    }

private:
    // The swapchain's images turned (present_rotate.h): a bitmap is drawn in memory of ours (canvas) and put turned into
    // its buffer, and its copy goes where the turned rectangle is. Never read back from the buffer: it is mapped GPU
    // memory, and turning the 360x170 counter out of it took 17 % of the presenting thread (a Legion Y700, 2026-11-29).
    std::vector<uint32_t> canvas_;
    Rgba* canvas(Buffer& b, uint32_t w, uint32_t h) {
        if (!present_rotate::degrees()) return reinterpret_cast<Rgba*>(b.data);
        if (canvas_.size() < size_t{w} * h) canvas_.resize(size_t{w} * h);
        return reinterpret_cast<Rgba*>(canvas_.data());
    }
    // w x h: the whole bitmap (in the canvas when turned); the region copies its top left part, which is what gets
    // turned. again: the bitmap changed since it was last put into this buffer.
    void overlay_copy(VkCommandBuffer cmd, const Buffer& b, VkImage image, VkBufferImageCopy region, uint32_t w, uint32_t h,
                      bool again) {
        if (present_rotate::degrees()) {
            const uint32_t rw = region.imageExtent.width, rh = region.imageExtent.height;
            (void)h;
            if (again) present_rotate::turn_pixels(canvas_.data(), w, rw, rh, static_cast<uint32_t*>(b.data));
            const VkRect2D to = present_rotate::turned({{region.imageOffset.x, region.imageOffset.y}, {rw, rh}});
            region.bufferOffset = 0;
            region.bufferRowLength = rh;  // (the turned part: rh wide, rw tall)
            region.bufferImageHeight = rw;
            region.imageOffset = {to.offset.x, to.offset.y, 0};
            region.imageExtent = {to.extent.width, to.extent.height, 1};
        }
        order_present_writes(cmd, image);
        vkCmdCopyBufferToImage(cmd, b.buffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    }
    static void trim(std::deque<int64_t>& q, int64_t now) {
        while (!q.empty() && now - q.front() > 1000000000) q.pop_front();
    }
    // El panel: cuánto asoma (0 a 1) en este instante, según cuándo se abrió o se cerró.
    float panel_shown(int64_t now) const {
        const float t = std::clamp(static_cast<float>(now - panel_at_) / kPanelSlideNs, 0.0f, 1.0f);
        const float eased = 1.0f - (1.0f - t) * (1.0f - t);
        return panel_open_ ? panel_from_ + (1.0f - panel_from_) * eased : panel_from_ * (1.0f - eased);
    }
    void set_panel(bool open, int64_t now) {
        if (open == panel_open_) return;
        panel_from_ = panel_shown(now);  // desde donde esté: abrirlo a medio esconderse no da un salto
        panel_open_ = open;
        panel_at_ = now;
        touched_at_ = now;
        if (open) {  // por si los ficheros cambiaron desde fuera
            const bool marked = has_setup() && access(data_file("elegir_carpeta").c_str(), F_OK) == 0;
            if (marked != choose_folder_) choose_folder_ = marked, panel_dirty_ = true;
            const bool tv = has_tv() && nnsdk::ini::on("tv_mode");
            if (tv != tv_) tv_ = tv, panel_dirty_ = true;
            const bool fg = nnsdk::ini::on("lsfg");
            if (fg != fg_) fg_ = fg, panel_dirty_ = true;
            const bool hc = nnsdk::ini::on("hud_compact");
            if (hc != compact_) compact_ = hc, panel_dirty_ = true;
        }
    }
    // Las filas del panel, en orden: el contador de FPS, el modo del HUD (compacto o completo) y la generación
    // de frames siempre; el modo TV si el port lo tiene; cambiar de carpeta si la app tiene pantalla de inicio.
    enum RowId { kRowFps, kRowHud, kRowFg, kRowTv, kRowFolder };
    static int rows(RowId* out) {
        int n = 0;
        out[n++] = kRowFps;
        out[n++] = kRowHud;
        out[n++] = kRowFg;
        if (has_tv()) out[n++] = kRowTv;
        if (has_setup()) out[n++] = kRowFolder;
        return n;
    }
    // ¿El port tiene modo TV (la consola en la base)? El loader pone NIER_TV_MODE en los que lo traen.
    static bool has_tv() {
        static const bool tv = getenv("NIER_TV_MODE") != nullptr;
        return tv;
    }
    // <datos>/<name>.
    static std::string data_file(const char* name) {
        const char* data = getenv("NIER_DATA");
        return std::string(data ? data : ".") + "/" + name;
    }
    // ¿La app tiene pantalla de inicio (la que pide la carpeta del juego)? El loader pone NIER_SETUP cuando la carpeta sale
    // de ella. Solo entonces tiene sentido la fila "Cambiar carpeta".
    static bool has_setup() {
        static const bool setup = getenv("NIER_SETUP") != nullptr;
        return setup;
    }
    // Los gestos, una vez por frame presentado.
    // Abrir: el gesto de "atrás" del sistema desde el borde derecho (el de la flecha; Android se queda con ese toque y al
    // juego solo le llega la tecla, que el loader convierte en NnsdkInput::hud_gesture), o un dedo que se posa en la mitad
    // derecha de la pantalla y va hacia la izquierda al menos un octavo de su ancho.
    // Con el panel fuera: un toque en una fila cambia su ajuste; un toque fuera del panel, deslizar hacia la derecha, el
    // mismo gesto del borde o un rato sin tocarlo lo esconden.
    void gestures(VkExtent2D extent, int64_t now) {
        const int w = static_cast<int>(extent.width);
        const int panel_w = w / 3;
        if (NnsdkInput* in = nnsdk::host().input) {
            const uint64_t gesture = in->hud_gesture.load(std::memory_order_acquire);
            if (!gesture_seen_) gesture_seen_ = true, gesture_ = gesture;  // lo de antes de empezar no cuenta
            if (gesture != gesture_) {
                gesture_ = gesture;
                // Si ese mismo toque ya lo abrió deslizando (el sistema tardó en quedárselo), no lo cierra.
                if (!(panel_open_ && opened_by_ == static_cast<uint32_t>(gesture >> 32))) set_panel(!panel_open_, now);
            }
        }
        Touch t;
        if (!read_touch(&t)) return;
        if (!touch_seen_) touch_seen_ = true, touch_handled_ = t.serial;
        if (t.serial != touch_handled_) {
            const int dx = t.x - t.sx, dy = t.y - t.sy;
            const bool ended = t.state != 1;
            if (t.state == 2) {
                touch_handled_ = t.serial;
            } else if (!panel_open_) {
                if (t.sx > w / 2 && dx < -w / 8 && std::abs(dy) * 2 < -dx) {
                    set_panel(true, now);
                    opened_by_ = t.serial;
                    touch_handled_ = t.serial;  // al levantar este mismo dedo no pasa nada más
                } else if (ended) {
                    touch_handled_ = t.serial;
                }
            } else if (dx > w / 12 && std::abs(dy) * 2 < dx) {
                set_panel(false, now);
                touch_handled_ = t.serial;
            } else if (ended) {
                if (std::abs(dx) < 32 && std::abs(dy) < 32) {
                    if (t.x < w - panel_w) {
                        set_panel(false, now);
                    } else {
                        touched_at_ = now;
                        const int row = t.y >= kPanelHeader ? (t.y - kPanelHeader) / kPanelRow : -1;
                        RowId ids[5];
                        if (row >= 0 && row < rows(ids)) {
                            if (ids[row] == kRowFps) set_hidden(!hidden_);
                            else if (ids[row] == kRowHud) set_compact(!compact_);
                            else if (ids[row] == kRowFg) set_fg(!fg_);
                            else if (ids[row] == kRowTv) set_tv(!tv_);
                            else set_choose_folder(!choose_folder_);
                        }
                    }
                }
                touch_handled_ = t.serial;
            }
        }
        if (panel_open_ && now - touched_at_ > kPanelIdleNs) set_panel(false, now);
    }
    void set_hidden(bool hidden) {
        hidden_ = hidden;
        panel_dirty_ = true;
        nnsdk::ini::set("fps_on", hidden ? "0" : "1");
        NVN_LOG("hud: contador de FPS %s desde el panel\n", hidden ? "apagado" : "encendido");
    }
    // "Cambiar carpeta": con el fichero <datos>/elegir_carpeta, la pantalla de inicio de la app (que normalmente arranca el
    // juego directamente) vuelve a salir la próxima vez que se abra, para elegir otra carpeta; ella misma borra el fichero.
    void set_choose_folder(bool on) {
        choose_folder_ = on;
        panel_dirty_ = true;
        const std::string file = data_file("elegir_carpeta");
        if (!on) {
            unlink(file.c_str());
        } else if (const int fd = open(file.c_str(), O_WRONLY | O_CREAT, 0644); fd >= 0) {
            close(fd);
        }
        NVN_LOG("hud: cambiar de carpeta al abrir la app: %s\n", on ? "sí" : "no");
    }
    // "Frame generation": the lsfg line of mhr.ini, which the presenter reads live (lsfg/framegen.cpp): on and off at
    // once, and kept for the next start
    void set_fg(bool on) {
        fg_ = on;
        panel_dirty_ = true;
        nnsdk::ini::set("lsfg", on ? "1" : "0");
        NVN_LOG("hud: frame generation %s from the panel\n", on ? "on" : "off");
    }
    // "Modo del HUD": compacto (solo el FPS grande y las pastillas del frame: DR, ms, 1 % low) o completo.
    // hud_compact en mhr.ini, en vivo (NVN_FLAG lo relee cada segundo) y guardado para la próxima vez.
    void set_compact(bool on) {
        compact_ = on;
        panel_dirty_ = true;
        nnsdk::ini::set("hud_compact", on ? "1" : "0");
        NVN_LOG("hud: modo compacto %s desde el panel\n", on ? "sí" : "no");
    }
    // "TV mode": with tv_mode in mhr.ini the game thinks it's docked (more resolution, Pro Controller) from the next
    // time it opens; the mode is decided at start-up (nnsdk::tv_mode).
    void set_tv(bool on) {
        tv_ = on;
        panel_dirty_ = true;
        nnsdk::ini::set("tv_mode", on ? "1" : "0");
        NVN_LOG("hud: modo TV al abrir la app: %s\n", on ? "sí" : "no");
    }
    void record_panel(Uploads& uploads, VkCommandBuffer cmd, VkImage image, VkExtent2D extent, bool bgra, int64_t now) {
        const uint32_t w = extent.width / 3, h = extent.height;
        if (w < 360 || h < static_cast<uint32_t>(kPanelHeader + kPanelRow)) return;
        const uint32_t visible = static_cast<uint32_t>(panel_shown(now) * w + 0.5f);
        if (!visible) return;
        if (panel_w_ != w || panel_h_ != h || panel_bgra_ != bgra) panel_dirty_ = true;
        if (hidden_ != panel_drawn_hidden_) panel_dirty_ = true;  // lo apagaron con el fichero, desde fuera
        if (panel_degrees_ != present_rotate::degrees()) panel_dirty_ = true;
        if (panel_dirty_) {
            // A submitted copy retains its immutable pixels until its own fence signals.
            if (panel_.use_count() > 1) panel_.reset();
            if (!reserve(panel_, w, h)) return;
            panel_degrees_ = present_rotate::degrees();
            panel_w_ = w;
            panel_h_ = h;
            panel_bgra_ = bgra;
            panel_dirty_ = false;
            panel_drawn_hidden_ = hidden_;
            if (panel_degrees_) {  // (in memory of ours, then turned whole into the buffer: w x h there is h x w)
                if (panel_canvas_.size() < size_t{w} * h) panel_canvas_.resize(size_t{w} * h);
                draw_panel(reinterpret_cast<Rgba*>(panel_canvas_.data()), bgra);
                present_rotate::turn_pixels(panel_canvas_.data(), w, w, h, static_cast<uint32_t*>(panel_->data));
            } else {
                draw_panel(reinterpret_cast<Rgba*>(panel_->data), bgra);
            }
        }
        // Asoma por el borde derecho: las `visible` primeras columnas del panel, pegadas al borde.
        VkBufferImageCopy region{};
        region.bufferRowLength = w;
        region.bufferImageHeight = h;
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.imageOffset = {static_cast<int32_t>(extent.width - visible), 0, 0};
        region.imageExtent = {visible, h, 1};
        uploads.panel = panel_;
        if (panel_degrees_) {
            // The first `visible` columns of the panel are rows of its turned bitmap (h wide): the first ones turned 90,
            // the last ones turned 270
            const VkRect2D to = present_rotate::turned({{region.imageOffset.x, 0}, {visible, h}});
            region.bufferOffset = panel_degrees_ == 90 ? 0 : VkDeviceSize{w - visible} * h * 4;
            region.bufferRowLength = h;
            region.bufferImageHeight = visible;
            region.imageOffset = {to.offset.x, to.offset.y, 0};
            region.imageExtent = {to.extent.width, to.extent.height, 1};
        }
        order_present_writes(cmd, image);
        vkCmdCopyBufferToImage(cmd, panel_->buffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    }
    // La cabecera y una fila por ajuste: su nombre y un interruptor (verde con el pomo a la derecha, encendido; gris con el
    // pomo a la izquierda, apagado).
    void draw_panel(Rgba* px, bool bgra) const {
        const int w = static_cast<int>(panel_w_), h = static_cast<int>(panel_h_);
        const auto put = [&](int x, int y, Rgba c) {
            if (x < 0 || y < 0 || x >= w || y >= h) return;
            px[y * w + x] = bgra ? Rgba{c.b, c.g, c.r, c.a} : c;
        };
        const auto rect = [&](int x0, int y0, int rw, int rh, Rgba c) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) put(x, y, c);
        };
        const auto pill = [&](int x0, int y0, int pw, int ph, Rgba c) {  // rectángulo con los extremos redondos
            const int r = ph / 2;
            for (int y = 0; y < ph; y++)
                for (int x = 0; x < pw; x++) {
                    const int cx = x < r ? r : x >= pw - r ? pw - r - 1 : x, ex = x - cx, ey = y - r;
                    if (ex * ex + ey * ey <= r * r) put(x0 + x, y0 + y, c);
                }
        };
        const auto text = [&](int x, int y, int scale, const char* s, Rgba c) {
            for (; *s; s++, x += 6 * scale) {
                const Glyph* g = nullptr;
                for (const Glyph& f : kFont)
                    if (f.c == *s) g = &f;
                if (!g) continue;
                for (int r = 0; r < 7; r++)
                    for (int b = 0; b < 5; b++)
                        if (g->rows[r] & (0x10 >> b)) rect(x + b * scale, y + r * scale, scale, scale, c);
            }
        };
        const bool es = spanish();
        const int margin = 44;
        rect(0, 0, w, h, kBack);
        rect(0, 0, 4, h, kEdge);  // el canto que da al juego
        text(margin, (kPanelHeader - 7 * 6) / 2, 6, es ? "AJUSTES" : "SETTINGS", kText);
        rect(4, kPanelHeader - 3, w - 4, 3, kEdge);
        // Las filas de rows(): el contador de FPS, el modo TV y volver a elegir la carpeta del juego.
        struct Row {
            const char* es;
            const char* en;
            const char* hint_es;  // una línea pequeña debajo (o nullptr)
            const char* hint_en;
            bool on;
        };
        const Row all[] = {{"CONTADOR DE FPS", "FPS COUNTER", nullptr, nullptr, !hidden_},
                           {"MODO DO HUD", "HUD MODE", compact_ ? "COMPACTO" : "COMPLETO",
                            compact_ ? "COMPACT" : "FULL", compact_},
                           {"GENERAR FRAMES", "FRAME GEN", "X2 A 60 FPS", "X2 TO 60 FPS", fg_},
                           {"MODO TV", "TV MODE", "AL ABRIR LA APP", "AT NEXT START", tv_},
                           {"CAMBIAR CARPETA", "CHANGE FOLDER", "AL ABRIR LA APP", "AT NEXT START", choose_folder_}};
        RowId ids[5];
        const int count = rows(ids);
        int y = kPanelHeader;
        for (int k = 0; k < count; k++) {
            const Row& row = all[ids[k]];
            const int sw = 132, sh = 60, sx = w - sw - margin, sy = y + (kPanelRow - sh) / 2;
            if (row.hint_es) {
                text(margin, y + 30, 4, es ? row.es : row.en, kText);
                text(margin, y + 30 + 7 * 4 + 14, 3, es ? row.hint_es : row.hint_en, kDim);
            } else {
                text(margin, y + (kPanelRow - 7 * 4) / 2, 4, es ? row.es : row.en, kText);
            }
            pill(sx, sy, sw, sh, row.on ? kGood : kOff);
            pill(row.on ? sx + sw - sh + 5 : sx + 5, sy + 5, sh - 10, sh - 10, kKnob);
            rect(margin, y + kPanelRow - 2, w - 2 * margin, 2, kLine);
            y += kPanelRow;
        }
        // Al pie, cómo se cierra.
        text(margin, h - 70, 3, es ? "TOCA FUERA PARA CERRAR" : "TAP OUTSIDE TO CLOSE", kDim);
    }
    bool reserve(std::shared_ptr<Buffer>& buffer, uint32_t width, uint32_t height) {
        const VkDeviceSize size = VkDeviceSize{width} * height * 4;
        if (buffer && buffer->size >= size) return true;
        VkContext* c = vk();
        auto next = std::make_shared<Buffer>();
        next->device = c->device;
        next->size = size;
        Buffer& b = *next;
        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bi.size = size;
        bi.usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
        VkMemoryRequirements req;
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        if (vkCreateBuffer(c->device, &bi, nullptr, &b.buffer) != VK_SUCCESS) return fail();
        vkGetBufferMemoryRequirements(c->device, b.buffer, &req);
        ai.allocationSize = req.size;
        ai.memoryTypeIndex = find_memory(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        if (ai.memoryTypeIndex == UINT32_MAX || vkAllocateMemory(c->device, &ai, nullptr, &b.memory) != VK_SUCCESS ||
            vkBindBufferMemory(c->device, b.buffer, b.memory, 0) != VK_SUCCESS ||
            vkMapMemory(c->device, b.memory, 0, VK_WHOLE_SIZE, 0, &b.data) != VK_SUCCESS)
            return fail();
        buffer = std::move(next);
        return true;
    }
    bool fail() {
        NVN_LOG("hud: no se pudo crear su buffer; sin HUD\n");
        failed_ = true;
        return false;
    }

    // A small text file's first bytes (sysfs, /proc), or false if it can't be read from the app
    static bool read_file(const char* path, char* out, size_t size) {
        const int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) return false;
        const ssize_t n = read(fd, out, size - 1);
        close(fd);
        if (n <= 0) return false;
        out[n] = 0;
        return true;
    }
    // The GPU's busy %, from wherever this phone's driver puts it: Adreno's two kgsl files, or the one many Mali and
    // PowerVR kernels have. -1 where none of them can be read (most phones keep them from apps on newer Android).
    int gpu_busy() {
        static const char* const kPaths[] = {"/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                                             "/sys/class/kgsl/kgsl-3d0/gpubusy", "/sys/kernel/gpu/gpu_busy"};
        char buf[64];
        for (int k = gpu_source_ >= 0 ? gpu_source_ : 0; k < 3; k++) {
            if (gpu_source_ == -1) break;
            if (!read_file(kPaths[k], buf, sizeof buf)) {
                if (gpu_source_ >= 0) return -1;  // (it was readable a moment ago: a hiccup)
                continue;
            }
            int value = -1;
            if (k == 1) {  // "busy total": cycles in the last sample window
                unsigned long long busy = 0, total = 0;
                if (sscanf(buf, "%llu %llu", &busy, &total) == 2) value = total ? static_cast<int>(busy * 100 / total) : 0;
            } else {
                value = atoi(buf);
            }
            if (value < 0) continue;
            if (gpu_source_ < 0) NVN_LOG("hud: GPU load from %s\n", kPaths[k]);
            gpu_source_ = k;
            return std::min(value, 100);
        }
        if (gpu_source_ == -2) NVN_LOG("hud: this phone doesn't let apps read the GPU load\n");
        gpu_source_ = -1;
        return -1;
    }
    // Everything the lines show, twice a second (a few small reads: nothing next to a frame)
    void sample(int64_t now) {
        if (sampled_at_ && now - sampled_at_ < 500'000'000) return;
        char buf[512];
        uint64_t ticks = 0;
        if (read_file("/proc/self/stat", buf, sizeof buf)) {
            // (after the name in brackets: state, then 10 fields, then utime and stime)
            if (const char* p = strrchr(buf, ')')) {
                unsigned long ut = 0, st = 0;
                if (sscanf(p + 2, "%*c %*d %*d %*d %*d %*d %*u %*u %*u %*u %*u %lu %lu", &ut, &st) == 2) ticks = ut + st;
            }
        }
        if (sampled_at_ && ticks >= cpu_ticks_) {
            static const double hz = static_cast<double>(sysconf(_SC_CLK_TCK));
            static const double cores = static_cast<double>(std::max(1L, sysconf(_SC_NPROCESSORS_CONF)));
            const double busy = static_cast<double>(ticks - cpu_ticks_) / hz, wall = (now - sampled_at_) / 1e9;
            cpu_ = static_cast<int>(std::min(100.0, 100.0 * busy / (wall * cores)) + 0.5);
        }
        cpu_ticks_ = ticks;
        sampled_at_ = now;
        if (!NVN_FLAG("no_hud_gpu")) {
            gpu_ = gpu_busy();
            // Our own figure where the phone gives none, or gives zero for good (a Legion Y700's gpubusy reads "0 0"):
            // the GPU's time on the game's command buffers over the time that passed
            const uint64_t work = gpu_work_ns();
            if (gpu_ > 0) gpu_file_works_ = true;
            if (!gpu_file_works_ && gpu_seen_at_ && now > gpu_seen_at_ && work >= gpu_work_seen_)
                gpu_ = static_cast<int>(std::min<uint64_t>(100, (work - gpu_work_seen_) * 100 / static_cast<uint64_t>(now - gpu_seen_at_)));
            gpu_work_seen_ = work;
            gpu_seen_at_ = now;
        }
        if (read_file("/proc/self/statm", buf, sizeof buf)) {
            unsigned long size = 0, resident = 0;
            if (sscanf(buf, "%lu %lu", &size, &resident) == 2)
                ram_app_ = static_cast<float>(resident * static_cast<double>(getpagesize()) / 1073741824.0);
        }
        if (read_file("/proc/meminfo", buf, sizeof buf)) {
            unsigned long total = 0, available = 0;
            if (const char* t = strstr(buf, "MemTotal:")) sscanf(t + 9, "%lu", &total);
            if (const char* a = strstr(buf, "MemAvailable:")) sscanf(a + 13, "%lu", &available);
            if (total) ram_total_ = total / 1048576.0f, ram_used_ = (total - std::min(total, available)) / 1048576.0f;
        }
        // The game's frames: their average length over the last half second or so, and the 1 % low (the fps of the
        // slowest 1 % of the last 300)
        if (!intervals_.empty()) {
            const size_t n = std::min<size_t>(intervals_.size(), 15);
            double sum = 0;
            for (size_t k = intervals_.size() - n; k < intervals_.size(); k++) sum += intervals_[k];
            frame_ms_ = static_cast<float>(sum / n);
            std::vector<double> sorted(intervals_.begin(), intervals_.end());
            const size_t at = sorted.size() - 1 - sorted.size() / 100;
            std::nth_element(sorted.begin(), sorted.begin() + at, sorted.end());
            low_fps_ = sorted[at] > 0 ? static_cast<float>(1000.0 / sorted[at]) : 0.0f;
        }
    }
    // El panel "Neon Biohazard": el FPS grande arriba y, debajo, las pastillas con el resto (DR, ms,
    // 1 % low, CPU, GPU, RAM, HEAT y, si hace falta, SHADERS o DEBUG), en filas que fluyen hasta
    // max_row_w — el panel vive arriba, a la derecha del botón L, con aire por encima de la pestaña
    // (record() le pasa el origen). Compacto (hud_compact en mhr.ini, o el cajón lateral) solo trae el
    // FPS y las pastillas del frame (DR, ms, 1 % low). Esquinas cortadas en ángulo y borde con degradado
    // morado → cian, como el mockup aprobado; el cristal no es translúcido de verdad (la copia al swapchain
    // es opaca) ni hay brillo: es el RGB de THEME. bw, bh: la parte del buffer dibujada.
    void draw_stats(Rgba* px, bool bgra, int max_row_w, uint32_t* bw, uint32_t* bh) {
        if (last_real_ - text_at_ > 250000000 || !text_at_) {
            text_at_ = last_real_;
            shown_ = static_cast<int>(reals_.size() + generated_.size());
        }
        const bool compact = NVN_FLAG("hud_compact");
        // -- textos --
        char fps_num[8];
        snprintf(fps_num, sizeof fps_num, "%d", std::min(shown_, 999));
        const int target = generated_.empty() ? 30 : 60;
        const Rgba fps_color = shown_ >= target - 1 ? kHudFps : shown_ >= target * 5 / 6 ? kHudWarn : kHudBad;
        char real_part[16] = "";
        if (!generated_.empty())
            snprintf(real_part, sizeof real_part, "  %d REAL", static_cast<int>(reals_.size()));
        // -- pastillas: nombre arriba (pequeño, cian), valor abajo (más grande, blanco) --
        struct Chip {
            char label[10];
            char value[16];
            int alert;  // 0 normal, 1 ámbar, 2 rojo: tiñe el valor y el borde de la pastilla
        };
        Chip chips[9];
        int nchips = 0;
        // La resolución dinámica (window.cpp, dynres_re6): a qué nivel va el juego. Con las sombras apagadas
        // (0,50x siempre) la pastilla lo avisa en ámbar (antes era la línea "DR 0,50X SEM SOMBRAS").
        // (2026-12-07, 0.3.7: shadow_off_75 removido — a 0,75x as sombras ficam ligadas.)
        if (const int level = nvn::dynres_level(); level == 75 || level == 50) {
            const bool shadows_off = level == 50;
            snprintf(chips[nchips].label, sizeof chips[0].label, "DR");
            snprintf(chips[nchips].value, sizeof chips[0].value, level == 50 ? "0.50x" : "0.75x");
            chips[nchips].alert = shadows_off ? 1 : 0;
            nchips++;
        }
        if (!NVN_FLAG("no_hud_frametime")) {
            snprintf(chips[nchips].label, sizeof chips[0].label, "MS");
            snprintf(chips[nchips].value, sizeof chips[0].value, "%.1f", frame_ms_);
            chips[nchips].alert = 0;
            nchips++;
            snprintf(chips[nchips].label, sizeof chips[0].label, "1%% LOW");
            snprintf(chips[nchips].value, sizeof chips[0].value, "%.0f", low_fps_);
            chips[nchips].alert = 0;
            nchips++;
        }
        if (!compact) {
            if (!NVN_FLAG("no_hud_cpu")) {
                snprintf(chips[nchips].label, sizeof chips[0].label, "CPU");
                if (cpu_ >= 0) snprintf(chips[nchips].value, sizeof chips[0].value, "%d%%", cpu_);
                else snprintf(chips[nchips].value, sizeof chips[0].value, "--");
                chips[nchips].alert = cpu_ >= 85 ? 1 : 0;
                nchips++;
            }
            if (!NVN_FLAG("no_hud_gpu")) {
                snprintf(chips[nchips].label, sizeof chips[0].label, "GPU");
                if (gpu_ >= 0) snprintf(chips[nchips].value, sizeof chips[0].value, "%d%%", gpu_);
                else snprintf(chips[nchips].value, sizeof chips[0].value, "N/A");
                chips[nchips].alert = gpu_ >= 95 ? 1 : 0;
                nchips++;
            }
            if (!NVN_FLAG("no_hud_ram")) {
                snprintf(chips[nchips].label, sizeof chips[0].label, "RAM");
                snprintf(chips[nchips].value, sizeof chips[0].value, "%.1f GB", ram_app_);
                chips[nchips].alert = ram_total_ > 0 && ram_used_ > ram_total_ * 0.9f ? 1 : 0;
                nchips++;
            }
            if (!NVN_FLAG("no_hud_heat")) {
                const float h = nvn::thermal_headroom();
                snprintf(chips[nchips].label, sizeof chips[0].label, "HEAT");
                if (h >= 0.0f) snprintf(chips[nchips].value, sizeof chips[0].value, "%d%%",
                                        static_cast<int>(h * 100.0f + 0.5f));
                else snprintf(chips[nchips].value, sizeof chips[0].value, "N/A");
                chips[nchips].alert = h >= 0.95f ? 2 : h >= 0.8f ? 1 : 0;
                nchips++;
            }
            if (!NVN_FLAG("no_hud_shaders")) {
                const int building = g_building.load(std::memory_order_relaxed);
                if (building > 0) {  // en reposo no hay pastilla: que no esté ya dice que es 0
                    snprintf(chips[nchips].label, sizeof chips[0].label, "SHADERS");
                    snprintf(chips[nchips].value, sizeof chips[0].value, "%d", std::max(building, 0));
                    chips[nchips].alert = 1;
                    nchips++;
                }
            }
            // Debug → Detailed log o GPU breadcrumbs: el juego va a un tercio de su velocidad o menos con
            // cualquiera de los dos, y parece stutter y pocos FPS. Dicho aquí, para que no se tome por que
            // el port va lento.
            if (NVN_FLAG("verbose_log") || NVN_FLAG("breadcrumbs") || NVN_FLAG("breadcrumbs_compute") ||
                NVN_FLAG("breadcrumbs_light")) {
                snprintf(chips[nchips].label, sizeof chips[0].label, "DEBUG");
                snprintf(chips[nchips].value, sizeof chips[0].value, "SLOW");
                chips[nchips].alert = 2;
                nchips++;
            }
        }
        // -- medidas --
        // (cada pastilla: nombre escala 2, valor escala 3; 6 de margen arriba y abajo, 4 entre las líneas)
        const int chip_h = 6 + 14 + 4 + 21 + 6;
        const int chip_gap = 8, row_gap = 8;
        int chip_w[9];
        for (int k = 0; k < nchips; k++) {
            chip_w[k] = std::max(static_cast<int>(strlen(chips[k].label)) * 12,
                                 static_cast<int>(strlen(chips[k].value)) * 18) +
                        2 * 8;
        }
        const int hero_w = static_cast<int>(strlen(fps_num)) * 36 + 8 + 3 * 18 +
                           (real_part[0] ? 8 + static_cast<int>(strlen(real_part)) * 12 : 0);
        const int tab_w = static_cast<int>(strlen("NEON BIOHAZARD")) * 12 + 16;
        // Las pastillas fluyen en filas de, como mucho, max_row_w: la que no cabe baja a la siguiente fila.
        // (Si aparece SHADERS o DEBUG, se suma una fila; la que hay no se aprieta.)
        int row_start[9], row_n[9], row_w[9], nrows = 0;
        for (int k = 0; k < nchips;) {
            int rw = 0, m = k;
            while (m < nchips && rw + (m > k ? chip_gap : 0) + chip_w[m] <= max_row_w) {
                rw += (m > k ? chip_gap : 0) + chip_w[m];
                m++;
            }
            if (m == k) {  // una pastilla sola ya es más ancha que la fila: va sola, y el panel crece hasta ella
                rw = chip_w[k];
                m = k + 1;
            }
            row_start[nrows] = k;
            row_n[nrows] = m - k;
            row_w[nrows] = rw;
            nrows++;
            k = m;
        }
        int rows_w = 0;
        for (int r = 0; r < nrows; r++) rows_w = std::max(rows_w, row_w[r]);
        const int w = std::min<int>(kStatsW, std::max({hero_w, rows_w, tab_w}) + 2 * kStatsPad);
        const int h = std::min<int>(kStatsH, 11 + 8 + 42 + (nchips ? 10 + nrows * chip_h + (nrows - 1) * row_gap : 0) + 8);
        const auto put = [&](int x, int y, Rgba c) {
            if (x < 0 || y < 0 || x >= w || y >= h) return;
            px[y * static_cast<int>(kStatsW) + x] = bgra ? Rgba{c.b, c.g, c.r, c.a} : c;
        };
        // Degradado morado → cian en diagonal (abajo a la izquierda → arriba a la derecha), como el mockup.
        const auto grad = [&](int x, int y, int bw, int bh) {
            const int t = std::clamp((x + (bh - 1 - y)) * 255 / std::max(1, bw + bh - 2), 0, 255);
            return Rgba{static_cast<uint8_t>(kHudGradA.r + (kHudGradB.r - kHudGradA.r) * t / 255),
                        static_cast<uint8_t>(kHudGradA.g + (kHudGradB.g - kHudGradA.g) * t / 255),
                        static_cast<uint8_t>(kHudGradA.b + (kHudGradB.b - kHudGradA.b) * t / 255), 255};
        };
        // Rectángulo con las esquinas cortadas en ángulo (cut): lo de fuera no se dibuja.
        const auto chamfer = [&](int x0, int y0, int rw, int rh, int cut, const Rgba& c) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int dx = std::min(x - x0, x0 + rw - 1 - x);
                    const int dy = std::min(y - y0, y0 + rh - 1 - y);
                    if (dx + dy >= cut) put(x, y, c);
                }
        };
        const auto chamfer_grad = [&](int x0, int y0, int rw, int rh, int cut) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int dx = std::min(x - x0, x0 + rw - 1 - x);
                    const int dy = std::min(y - y0, y0 + rh - 1 - y);
                    if (dx + dy >= cut) put(x, y, grad(x - x0, y - y0, rw, rh));
                }
        };
        // Rectángulo con las esquinas redondeadas (radio r): para las pastillas.
        const auto rrect = [&](int x0, int y0, int rw, int rh, int r, const Rgba& c) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int cx = std::clamp(x - x0, r, rw - 1 - r);
                    const int cy = std::clamp(y - y0, r, rh - 1 - r);
                    const int ex = x - x0 - cx, ey = y - y0 - cy;
                    if (ex * ex + ey * ey <= r * r) put(x, y, c);
                }
        };
        const auto rrect_grad = [&](int x0, int y0, int rw, int rh, int r) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int cx = std::clamp(x - x0, r, rw - 1 - r);
                    const int cy = std::clamp(y - y0, r, rh - 1 - r);
                    const int ex = x - x0 - cx, ey = y - y0 - cy;
                    if (ex * ex + ey * ey <= r * r) put(x, y, grad(x - x0, y - y0, rw, rh));
                }
        };
        const auto text = [&](int x, int y, int scale, const char* s, Rgba c) {
            for (; *s; s++, x += 6 * scale) {
                const Glyph* g = nullptr;
                for (const Glyph& f : kFont)
                    if (f.c == *s) g = &f;
                if (!g) continue;  // (un espacio)
                for (int r = 0; r < 7; r++)
                    for (int b = 0; b < 5; b++)
                        if (g->rows[r] & (0x10 >> b))
                            for (int dy = 0; dy < scale; dy++)
                                for (int dx = 0; dx < scale; dx++) put(x + b * scale + dx, y + r * scale + dy, c);
            }
        };
        // -- dibujo --
        chamfer_grad(0, 11, w, h - 11, 12);          // el borde del panel: degradado
        chamfer(2, 13, w - 4, h - 15, 10, kHudBack);  // el fondo, 2 px dentro
        // La pestaña, a caballo del borde superior, centrada (más grande que antes: se lee).
        const int tab_x = (w - tab_w) / 2;
        chamfer_grad(tab_x, 0, tab_w, 22, 6);
        chamfer(tab_x + 1, 1, tab_w - 2, 20, 5, kHudBack);
        text(tab_x + 8, 4, 2, "NEON BIOHAZARD", kHudTabText);
        // El FPS grande, con "FPS" al lado, abajo alineado.
        int x = kStatsPad;
        const int hero_y = 11 + 8;
        text(x, hero_y, 6, fps_num, fps_color);
        x += static_cast<int>(strlen(fps_num)) * 36 + 8;
        text(x, hero_y + 42 - 21, 3, "FPS", kHudFpsLabel);
        x += 3 * 18 + 8;
        if (real_part[0]) text(x, hero_y + 42 - 14, 2, real_part, kHudDim);
        // Las pastillas, en filas, cada fila centrada en el panel.
        if (nchips) {
            int cy = hero_y + 42 + 10;
            for (int r = 0; r < nrows; r++) {
                int cx = kStatsPad + (rows_w - row_w[r]) / 2;
                for (int j = 0; j < row_n[r]; j++) {
                    const int k = row_start[r] + j;
                    const Chip& chip = chips[k];
                    const int cw = chip_w[k];
                    // El borde: 1 px, degradado si va bien, ámbar/rojo si avisa.
                    if (chip.alert) {
                        const Rgba edge = chip.alert == 2 ? kHudBad : kHudWarn;
                        rrect(cx, cy, cw, chip_h, 8, edge);
                    } else {
                        rrect_grad(cx, cy, cw, chip_h, 8);
                    }
                    rrect(cx + 1, cy + 1, cw - 2, chip_h - 2, 7, kHudChip);
                    const Rgba vcolor = chip.alert == 2 ? kHudBad : chip.alert == 1 ? kHudWarn : kHudText;
                    const int lw = static_cast<int>(strlen(chip.label)) * 12;
                    const int vw = static_cast<int>(strlen(chip.value)) * 18;
                    text(cx + (cw - lw) / 2, cy + 6, 2, chip.label, kHudFpsLabel);
                    text(cx + (cw - vw) / 2, cy + 6 + 14 + 4, 3, chip.value, vcolor);
                    cx += cw + chip_gap;
                }
                cy += chip_h + row_gap;
            }
        }
        *bw = static_cast<uint32_t>(w);
        *bh = static_cast<uint32_t>(h);
    }

    void draw(Rgba* px, bool bgra) {
        const auto put = [&](int x, int y, Rgba c) {
            if (x < 0 || y < 0 || x >= static_cast<int>(kW) || y >= static_cast<int>(kH)) return;
            px[y * kW + x] = bgra ? Rgba{c.b, c.g, c.r, c.a} : c;
        };
        const auto grad = [&](int x, int y, int bw, int bh) {
            const int t = std::clamp((x + (bh - 1 - y)) * 255 / std::max(1, bw + bh - 2), 0, 255);
            return Rgba{static_cast<uint8_t>(kHudGradA.r + (kHudGradB.r - kHudGradA.r) * t / 255),
                        static_cast<uint8_t>(kHudGradA.g + (kHudGradB.g - kHudGradA.g) * t / 255),
                        static_cast<uint8_t>(kHudGradA.b + (kHudGradB.b - kHudGradA.b) * t / 255), 255};
        };
        const auto chamfer = [&](int x0, int y0, int rw, int rh, int cut, const Rgba& c) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int dx = std::min(x - x0, x0 + rw - 1 - x);
                    const int dy = std::min(y - y0, y0 + rh - 1 - y);
                    if (dx + dy >= cut) put(x, y, c);
                }
        };
        const auto chamfer_grad = [&](int x0, int y0, int rw, int rh, int cut) {
            for (int y = y0; y < y0 + rh; y++)
                for (int x = x0; x < x0 + rw; x++) {
                    const int dx = std::min(x - x0, x0 + rw - 1 - x);
                    const int dy = std::min(y - y0, y0 + rh - 1 - y);
                    if (dx + dy >= cut) put(x, y, grad(x - x0, y - y0, rw, rh));
                }
        };
        const auto text = [&](int x, int y, int scale, const char* s, Rgba c) {
            for (; *s; s++, x += 6 * scale) {
                const Glyph* g = nullptr;
                for (const Glyph& f : kFont)
                    if (f.c == *s) g = &f;
                if (!g) continue;
                for (int r = 0; r < 7; r++)
                    for (int b = 0; b < 5; b++)
                        if (g->rows[r] & (0x10 >> b))
                            for (int dy = 0; dy < scale; dy++)
                                for (int dx = 0; dx < scale; dx++) put(x + b * scale + dx, y + r * scale + dy, c);
            }
        };
        // El mismo marco que la caja: esquinas cortadas y borde con degradado.
        chamfer_grad(0, 0, kW, kH, 8);
        chamfer(2, 2, kW - 4, kH - 4, 6, kHudBack);

        // El número cambia cuatro veces por segundo, para que se pueda leer.
        if (last_real_ - text_at_ > 250000000 || !text_at_) {
            text_at_ = last_real_;
            shown_ = static_cast<int>(reals_.size() + generated_.size());
        }
        // A su ritmo (30, o 60 con LSFG) en blanco hielo; amarillo si se queda corto, rojo si va mal.
        const int target = generated_.empty() ? 30 : 60;
        const Rgba color = shown_ >= target - 1 ? kHudFps : shown_ >= target * 5 / 6 ? kHudWarn : kHudBad;
        char line[8];
        snprintf(line, sizeof line, "%d", std::min(shown_, 99));
        const int width = static_cast<int>(strlen(line)) * 6 * 5 - 5;
        text((static_cast<int>(kW) - width) / 2, (static_cast<int>(kH) - 7 * 5) / 2, 5, line, color);
    }

    std::shared_ptr<Buffer> panel_;
    bool panel_bgra_ = false;
    // What the overlay's lines show, read twice a second (sample)
    int64_t sampled_at_ = 0;
    uint64_t cpu_ticks_ = 0;  // the process's user + system time, in clock ticks, at sampled_at_
    int cpu_ = -1, gpu_ = -1, gpu_source_ = -2;  // % (-1: can't be read here); gpu_source_ -2: not looked yet
    float ram_app_ = 0.0f, ram_used_ = 0.0f, ram_total_ = 0.0f;  // GB
    float frame_ms_ = 0.0f, low_fps_ = 0.0f;
    bool failed_ = false;
    bool hidden_ = true, flag_ = true, flag_seen_ = false;  // the counter off; what fps_on said last (inverted)
    bool panel_open_ = false, touch_seen_ = false, gesture_seen_ = false;
    uint64_t gpu_work_seen_ = 0;   // gpu_work_ns at the last sample
    int64_t gpu_seen_at_ = 0;
    bool gpu_file_works_ = false;  // the phone's own GPU load has been above zero
    int panel_degrees_ = 0;  // how the panel's bitmap was turned when it was drawn (present_rotate)
    std::vector<uint32_t> panel_canvas_;
    bool panel_dirty_ = true, panel_drawn_hidden_ = false;  // hay que redibujarlo; el estado con el que se dibujó
    bool choose_folder_ = false;                   // la fila "Cambiar carpeta" (el fichero <datos>/elegir_carpeta)
    bool tv_ = false;                              // the "TV mode" row (tv_mode in mhr.ini)
    bool fg_ = nnsdk::ini::on("lsfg");             // the "Frame gen" row (lsfg in mhr.ini)
    bool compact_ = nnsdk::ini::on("hud_compact");  // the "HUD mode" row: compact, or full
    uint32_t panel_w_ = 0, panel_h_ = 0;           // el tamaño con el que se crearon sus buffers
    float panel_from_ = 0.0f;                     // lo que asomaba cuando se abrió o se cerró por última vez
    int64_t panel_at_ = 0, touched_at_ = 0;       // cuándo fue eso, y la última vez que se tocó
    uint32_t touch_handled_ = 0;                  // el toque (NnsdkInput::touch_serial) ya atendido
    uint32_t opened_by_ = 0;                      // el toque que lo abrió deslizando
    uint64_t gesture_ = 0;                        // el último NnsdkInput::hud_gesture atendido
    std::deque<double> intervals_;          // ms entre frames reales (para el 1 % más lento, si vuelve a hacer falta)
    std::deque<int64_t> reals_, generated_;  // en el último segundo
    int64_t last_real_ = 0, text_at_ = 0;
    int shown_ = 0;
};

Hud g_hud;

}  // namespace

void real_frame(int64_t now_ns) { g_hud.real_frame(now_ns); }
void shader_queued() { g_building.fetch_add(1, std::memory_order_relaxed); }
void shader_done() { g_building.fetch_sub(1, std::memory_order_relaxed); }
void generated_frame() { g_hud.generated_frame(); }
void record(Uploads& uploads, VkCommandBuffer cmd, VkImage image, VkExtent2D extent, VkFormat format) {
    g_hud.record(uploads, cmd, image, extent, format);
}

}  // namespace nvn::hud
