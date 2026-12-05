#pragma once
#include "nnsdk/nvn/vk.h"
#include "nnsdk/re6_sight.h"

namespace nvn {
struct Texture;

// De un z/w leído (0 en el near, 1 en el far) a la distancia a lo largo de la vista, con la a y la b de la
// proyección (z/w = a + b/w): 0 si no hay nada dibujado ahí o está detrás de la cámara. (sight_probe.cpp)
float sight_depth_to_distance(float d, float a, float b);

// The compute pipeline that reads the depths (shaders/sight_depth.comp): made the first time it is asked for; null if
// it can't be made. Its set: 0 the depth texture (a combined image sampler), 1 the probe's buffer (a storage buffer).
struct SightReader {
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout = VK_NULL_HANDLE;
    VkSampler sampler = VK_NULL_HANDLE;
    uint32_t groups = 0;  // of the dispatch (x)
};
const SightReader* sight_reader();

// One reading of the scene's depth at the pixels of the points re6_sight.h's asker watches. The executor has a few:
// fill() when it is about to record the dispatch (the pixels go into the buffer), collect() once the GPU has run it.
struct SightProbe {
    VkBuffer buffer = VK_NULL_HANDLE;  // the pixels asked for and, after them, their depths
    VkDeviceMemory memory = VK_NULL_HANDLE;
    uint8_t* mapped = nullptr;
    float a = 0, b = 0;  // the projection's depth: z/w = a + b/w
    int count = 0;
    int width = 0, height = 0;  // the depth texture's (DEBUG: sight_log)
    const void* texture = nullptr;
    struct Sample {
        uint64_t id;
        float distance;  // the point's w
        bool on_screen;
    } samples[nnsdk::kSightPoints];

    // false: nothing to read (nobody asks, or no buffer)
    bool fill(const Texture& depth, const float matrix[16]);
    void collect();
    // Oclusión (M1, 2026-12-05): lo mismo que fill(), pero una rejilla regular sobre toda la imagen (grid_x por
    // grid_y puntos, en los slots 0..grid_x*grid_y-1) en vez de los puntos del aim assist. No pide sight: se
    // muestrea siempre que la escena tenga profundidad, para decidir en el frame siguiente qué draws están
    // detrás de una pared. grid_value() lee el z/w de un slot, una vez la GPU ha corrido el dispatch.
    bool fill_grid(const Texture& depth, const float matrix[16], int grid_x, int grid_y);
    float grid_value(int slot) const;
};
}  // namespace nvn
