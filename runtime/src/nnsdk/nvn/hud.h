#pragma once
// Contador de FPS arriba, a la derecha del botón táctil L, estilo "Neon Biohazard": el número grande en
// blanco hielo arriba y, debajo, las pastillas con el resto (DR, ms, 1 % low, CPU, GPU, RAM, HEAT y, si hace
// falta, SHADERS o DEBUG) en filas con aire, todo en un panel de cristal casi negro con las esquinas cortadas
// y el borde con degradado del morado grafiti al cian hielo. Los colores están todos en el bloque THEME de hud.cpp.
// Compacto (hud_compact en mhr.ini, o el cajón lateral) solo trae el FPS y las pastillas del frame. With any of the
// overlay's other lines off (no_hud_frametime, no_hud_cpu, no_hud_gpu, no_hud_ram, no_hud_shaders in mhr.ini;
// live) the pill goes away; with all of them off it becomes just the number, in the same frame. Lo dibuja la
// CPU en un buffer pequeño que se copia tal cual sobre la imagen del swapchain, después del escalado del
// frame. fps_on (mhr.ini) lo muestra en vivo; sin él, oculto.
// Panel de ajustes: un cajón de un tercio de la pantalla que sale del borde derecho, con una fila por ajuste (el
// interruptor del contador de FPS, que queda guardado con ese mismo fichero, el modo del HUD — completo o
// compacto, hud_compact, en vivo — y el de la generación de frames: lsfg, en vivo). Se abre con el gesto de "atrás" del sistema
// desde el borde derecho (el de la flecha) o deslizando un dedo de derecha a izquierda desde la mitad derecha de la
// pantalla; un toque en una fila cambia su ajuste, y un toque fuera, deslizar hacia la derecha, el mismo gesto del borde
// u 8 s sin tocarlo lo esconden. Los toques y el gesto los deja el loader en NnsdkInput (host.h).
// En las apps con pantalla de inicio (NIER_SETUP en el entorno) hay una segunda fila, "Cambiar carpeta": la app arranca el
// juego directamente si ya tiene su carpeta, y con ese interruptor (el fichero <datos>/elegir_carpeta) la pantalla de inicio
// vuelve a salir la próxima vez que se abra.
// En los ports con modo TV (NIER_TV_MODE en el entorno) hay otra, "Modo TV" (el fichero <datos>/tv_mode): el juego cree
// estar en la base (más resolución, mando Pro) desde la próxima vez que se abra.

#include <cstdint>
#include <memory>

#include "nnsdk/nvn/vk.h"

namespace nvn::hud {

// window.cpp: se presentó un frame real (en el ritmo del juego, steady_clock en ns).
void real_frame(int64_t now_ns);
// lsfg/framegen.cpp: se presentó un frame generado.
void generated_frame();
// executor.cpp: a pipeline went to the background threads to be built, or came back from them (the overlay's
// "shaders building" line).
void shader_queued();
void shader_done();
// Copia el HUD sobre la imagen del swapchain, que está en TRANSFER_DST_OPTIMAL (entre el blit y la barrera a
// PRESENT_SRC). format es el del swapchain: solo se dibuja si es RGBA8 o BGRA8.
struct Buffer;
// Held by the submission slot until its fence completes.
struct Uploads {
    std::shared_ptr<Buffer> counter, panel;
};
void record(Uploads& uploads, VkCommandBuffer cmd, VkImage image, VkExtent2D extent, VkFormat format);

}  // namespace nvn::hud
