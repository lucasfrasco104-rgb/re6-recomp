#pragma once
// Contador de FPS arriba a la izquierda: un panel oscuro con borde y una franja de color (verde a su ritmo,
// amarillo corto, rojo mal): el FPS grande con el tiempo de frame al lado, una línea por grupo (1% low + GPU,
// CPU + RAM, calor + shaders), la resolución dinámica cuando el gobernador baja de nivel y un aviso si el log
// detallado está encendido. Tocar el panel lo alterna: completo -> resumido (solo FPS y DR) -> escondido; el
// modo completo/resumido queda en mhr.ini (hud_mode = 1 es resumido) y escondido es el fps_on de siempre, que
// el panel lateral vuelve a encender. Con todas las líneas apagadas (no_hud_* en mhr.ini) queda solo el número.
// Lo dibuja la CPU en un buffer pequeño; el panel se mezcla con la imagen del juego en la GPU
// (blend en hud.cpp: el fondo a 50% de alfa, el texto y el borde opacos) y si eso no se puede montar
// en este aparato, se copia opaco como antes. fps_on (mhr.ini) lo muestra en vivo; sin él, oculto.
// window.cpp: the swapchain is going away — drop the blend's framebuffers (their images die with it).
// Panel de ajustes: un cajón de un tercio de la pantalla que sale del borde derecho, con una fila por ajuste (el
// interruptor del contador de FPS, que queda guardado con ese mismo fichero, y el de la generación de frames: lsfg, en
// vivo). Se abre con el gesto de "atrás" del sistema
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
// window.cpp (destroy_swapchain): the swapchain's images are going away.
void forget_blend_targets();

}  // namespace nvn::hud
