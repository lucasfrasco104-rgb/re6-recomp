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
#include "nnsdk/nvn/shaders/spirv.h"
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

constexpr uint32_t kW = 56, kH = 34;       // the FPS number alone, when every stats line is off (scale-4 digits)
constexpr int32_t kX = 8, kY = 8;          // top-left corner, in window pixels
// The stats panel: big enough for scale-4 FPS + scale-3 grouped lines (at most six lines: FPS,
// 1% low + GPU, CPU + RAM, heat + shaders, dynamic resolution, debug warning).
constexpr uint32_t kStatsW = 600, kStatsH = 280;
constexpr int kStatsPad = 12, kStatsLines = 6;
constexpr int kAccent = 6;  // the coloured strip on the panel's left edge (the FPS colour)
// Full panel vs compact (FPS + DR only), kept in mhr.ini as hud_mode; hidden is fps_on as before.
constexpr int kModeFull = 0, kModeCompact = 1;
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
constexpr Rgba kBackHud{12, 12, 14, 128};  // the stats panel's background: 50% alpha, blended with the
                                            // game picture on the GPU (blend_draw below; draw_stats/draw only —
                                            // the side panel keeps kBack, it is still copied opaquely)
constexpr Rgba kGood{80, 210, 110, 255}, kWarn{235, 195, 60, 255}, kBad{235, 80, 70, 255};
constexpr Rgba kEdge{58, 58, 66, 255}, kText{232, 232, 238, 255}, kOff{74, 74, 84, 255}, kKnob{240, 240, 244, 255};
constexpr Rgba kDim{150, 150, 160, 255}, kLine{34, 34, 40, 255};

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

// The stats panel's background, semi-transparent (2026-12-05: Eai wants to see the game through
// it). Verified first: the comment in draw_stats was right about the copy path — vkCmdCopyBufferToImage
// overwrites the game pixels, it cannot blend — but wrong that blending has to cost 17%: that was
// the CPU reading the picture back. The blend is a draw on the GPU instead: the panel's bitmap as a
// sampled image, one fullscreen-triangle quad over the panel's rectangle, SRC_ALPHA over what is
// already on the swapchain image. Same shaders (present_turn.vert/frag) and push-descriptor pattern
// as the pre-rotation draw (present_rotate.cpp), same render-pass shape, only the attachment loads
// instead of clearing, and the render area is just the panel's rectangle (a full-screen load would
// read the whole picture back out of memory on this tile GPU). The panel's background is 50% alpha
// (kBackHud); the text, border, accent strip and divider stay opaque. Any failure at setup, or no
// push descriptors on this device, falls back to the opaque copy (today's path) and stays there; a
// framebuffer that cannot be made just skips the HUD for that frame.
struct BlendTarget {
    VkImage image = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkFramebuffer framebuffer = VK_NULL_HANDLE;
};
struct Blend {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkSampler sampler = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkRenderPass pass = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkFormat format = VK_FORMAT_UNDEFINED;
    std::vector<BlendTarget> targets;
    PFN_vkCmdPushDescriptorSetKHR push = nullptr;
    int image_layout = 0;  // 0 undefined, 1 transfer-dst, 2 shader-read
    bool failed = false, logged = false, target_logged = false, setup_logged = false;
};
Blend g_blend;

bool blend_fail(Blend& b, const char* why) {
    if (!b.logged) {
        b.logged = true;
        NVN_LOG("hud: panel opaco (%s); sin mezcla en la GPU\n", why);
    }
    b.failed = true;
    return false;
}
VkShaderModule blend_module(const uint32_t* code, size_t size) {
    VkShaderModuleCreateInfo mi{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    mi.codeSize = size;
    mi.pCode = code;
    VkShaderModule m = VK_NULL_HANDLE;
    if (vkCreateShaderModule(vk()->device, &mi, nullptr, &m) != VK_SUCCESS) return VK_NULL_HANDLE;
    return m;
}
void blend_drop_targets(Blend& b) {
    VkContext* c = vk();
    if (!c) return;
    for (const BlendTarget& t : b.targets) {
        if (t.framebuffer) vkDestroyFramebuffer(c->device, t.framebuffer, nullptr);
        if (t.view) vkDestroyImageView(c->device, t.view, nullptr);
    }
    b.targets.clear();
}
void blend_reset(Blend& b) {  // everything that depended on the swapchain's format
    VkContext* c = vk();
    blend_drop_targets(b);
    if (!c) return;
    if (b.pipeline) vkDestroyPipeline(c->device, b.pipeline, nullptr);
    if (b.pass) vkDestroyRenderPass(c->device, b.pass, nullptr);
    if (b.layout) vkDestroyPipelineLayout(c->device, b.layout, nullptr);
    if (b.set_layout) vkDestroyDescriptorSetLayout(c->device, b.set_layout, nullptr);
    if (b.sampler) vkDestroySampler(c->device, b.sampler, nullptr);
    if (b.view) vkDestroyImageView(c->device, b.view, nullptr);
    if (b.image) vkDestroyImage(c->device, b.image, nullptr);
    if (b.memory) vkFreeMemory(c->device, b.memory, nullptr);
    b.pipeline = VK_NULL_HANDLE;
    b.pass = VK_NULL_HANDLE;
    b.layout = VK_NULL_HANDLE;
    b.set_layout = VK_NULL_HANDLE;
    b.sampler = VK_NULL_HANDLE;
    b.view = VK_NULL_HANDLE;
    b.image = VK_NULL_HANDLE;
    b.memory = VK_NULL_HANDLE;
    b.format = VK_FORMAT_UNDEFINED;
    b.image_layout = 0;
}
bool blend_setup(Blend& b, VkFormat format) {
    if (b.failed) return false;
    if (b.pipeline && b.format == format) return true;
    VkContext* c = vk();
    if (!c) return blend_fail(b, "sin Vulkan");
    if (!c->push_descriptor) return blend_fail(b, "sin VK_KHR_push_descriptor");
    b.push = reinterpret_cast<PFN_vkCmdPushDescriptorSetKHR>(vkGetDeviceProcAddr(c->device, "vkCmdPushDescriptorSetKHR"));
    if (!b.push) return blend_fail(b, "sin vkCmdPushDescriptorSetKHR");
    if (b.pipeline) blend_reset(b);  // the format changed: drop what depended on it (the swapchain
                                     // was rebuilt first, and that waits for the presents in flight)
    // The sampler: nearest, so the glyphs stay crisp.
    VkSamplerCreateInfo si{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    si.addressModeU = si.addressModeV = si.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    si.magFilter = si.minFilter = VK_FILTER_NEAREST;
    si.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    if (vkCreateSampler(c->device, &si, nullptr, &b.sampler) != VK_SUCCESS) return blend_fail(b, "sin sampler");
    const VkDescriptorSetLayoutBinding binding{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                                               VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dl{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dl.flags = VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR;
    dl.bindingCount = 1;
    dl.pBindings = &binding;
    if (vkCreateDescriptorSetLayout(c->device, &dl, nullptr, &b.set_layout) != VK_SUCCESS)
        return blend_fail(b, "sin el layout del descriptor");
    const VkPushConstantRange pc{VK_SHADER_STAGE_VERTEX_BIT, 0, 24};
    VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    pl.setLayoutCount = 1;
    pl.pSetLayouts = &b.set_layout;
    pl.pushConstantRangeCount = 1;
    pl.pPushConstantRanges = &pc;
    if (vkCreatePipelineLayout(c->device, &pl, nullptr, &b.layout) != VK_SUCCESS)
        return blend_fail(b, "sin el layout del pipeline");
    // The render pass: one attachment, the swapchain image, loaded (the game picture is already on
    // it) and left in TRANSFER_DST_OPTIMAL, as the paths after the HUD expect it.
    VkAttachmentDescription at{};
    at.format = format;
    at.samples = VK_SAMPLE_COUNT_1_BIT;
    at.loadOp = VK_ATTACHMENT_LOAD_OP_LOAD;
    at.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    at.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    at.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    at.initialLayout = at.finalLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    const VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &ref;
    VkSubpassDependency deps[2]{};
    deps[0].srcSubpass = VK_SUBPASS_EXTERNAL;
    deps[0].dstSubpass = 0;
    deps[0].srcStageMask = VK_PIPELINE_STAGE_TRANSFER_BIT;
    deps[0].srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    deps[0].dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    deps[0].dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    deps[1].srcSubpass = 0;
    deps[1].dstSubpass = VK_SUBPASS_EXTERNAL;
    deps[1].srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    deps[1].srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    deps[1].dstStageMask = VK_PIPELINE_STAGE_TRANSFER_BIT;
    deps[1].dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT;
    VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
    rp.attachmentCount = 1;
    rp.pAttachments = &at;
    rp.subpassCount = 1;
    rp.pSubpasses = &sub;
    rp.dependencyCount = 2;
    rp.pDependencies = deps;
    if (vkCreateRenderPass(c->device, &rp, nullptr, &b.pass) != VK_SUCCESS) return blend_fail(b, "sin el render pass");
    const VkShaderModule vert = blend_module(k_present_turn_vert_spv, sizeof k_present_turn_vert_spv);
    const VkShaderModule frag = blend_module(k_present_turn_frag_spv, sizeof k_present_turn_frag_spv);
    VkPipelineShaderStageCreateInfo stages[2] = {{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO},
                                                 {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO}};
    stages[0].stage = VK_SHADER_STAGE_VERTEX_BIT;
    stages[0].module = vert;
    stages[0].pName = "main";
    stages[1].stage = VK_SHADER_STAGE_FRAGMENT_BIT;
    stages[1].module = frag;
    stages[1].pName = "main";
    VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
    VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
    ia.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
    vp.viewportCount = vp.scissorCount = 1;
    VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
    rs.polygonMode = VK_POLYGON_MODE_FILL;
    rs.cullMode = VK_CULL_MODE_NONE;
    rs.lineWidth = 1.0f;
    VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
    ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
    VkPipelineColorBlendAttachmentState blend{};
    blend.blendEnable = VK_TRUE;
    blend.srcColorBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA;
    blend.dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
    blend.colorBlendOp = VK_BLEND_OP_ADD;
    blend.srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
    blend.dstAlphaBlendFactor = VK_BLEND_FACTOR_ZERO;
    blend.alphaBlendOp = VK_BLEND_OP_ADD;
    blend.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT |
                           VK_COLOR_COMPONENT_A_BIT;
    VkPipelineColorBlendStateCreateInfo cb{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
    cb.attachmentCount = 1;
    cb.pAttachments = &blend;
    const VkDynamicState dynamic[2] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR};
    VkPipelineDynamicStateCreateInfo dy{VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO};
    dy.dynamicStateCount = 2;
    dy.pDynamicStates = dynamic;
    VkGraphicsPipelineCreateInfo gi{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
    gi.stageCount = 2;
    gi.pStages = stages;
    gi.pVertexInputState = &vi;
    gi.pInputAssemblyState = &ia;
    gi.pViewportState = &vp;
    gi.pRasterizationState = &rs;
    gi.pMultisampleState = &ms;
    gi.pColorBlendState = &cb;
    gi.pDynamicState = &dy;
    gi.layout = b.layout;
    gi.renderPass = b.pass;
    const VkResult r = vert && frag ? vkCreateGraphicsPipelines(c->device, VK_NULL_HANDLE, 1, &gi, nullptr, &b.pipeline)
                                    : VK_ERROR_INITIALIZATION_FAILED;
    if (vert) vkDestroyShaderModule(c->device, vert, nullptr);
    if (frag) vkDestroyShaderModule(c->device, frag, nullptr);
    if (r != VK_SUCCESS) return blend_fail(b, "sin el pipeline");
    // The panel's bitmap as a sampled image, in the swapchain's own format (the buffer's bytes are
    // already in that order: draw_stats swizzles them for BGRA).
    VkImageCreateInfo ii{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ii.imageType = VK_IMAGE_TYPE_2D;
    ii.format = format;
    ii.extent = {kStatsW, kStatsH, 1};
    ii.mipLevels = 1;
    ii.arrayLayers = 1;
    ii.samples = VK_SAMPLE_COUNT_1_BIT;
    ii.tiling = VK_IMAGE_TILING_OPTIMAL;
    ii.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    ii.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    if (vkCreateImage(c->device, &ii, nullptr, &b.image) != VK_SUCCESS) return blend_fail(b, "sin la imagen");
    VkMemoryRequirements req;
    vkGetImageMemoryRequirements(c->device, b.image, &req);
    VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    ai.allocationSize = req.size;
    ai.memoryTypeIndex = find_memory(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (ai.memoryTypeIndex == UINT32_MAX || vkAllocateMemory(c->device, &ai, nullptr, &b.memory) != VK_SUCCESS ||
        vkBindImageMemory(c->device, b.image, b.memory, 0) != VK_SUCCESS)
        return blend_fail(b, "sin memoria para la imagen");
    VkImageViewCreateInfo viw{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    viw.image = b.image;
    viw.viewType = VK_IMAGE_VIEW_TYPE_2D;
    viw.format = format;
    viw.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (vkCreateImageView(c->device, &viw, nullptr, &b.view) != VK_SUCCESS) return blend_fail(b, "sin la vista");
    b.format = format;
    if (!b.setup_logged) {
        b.setup_logged = true;
        NVN_LOG("hud: panel translúcido (mezcla en la GPU, fondo 50%%)\n");
    }
    return true;
}
const BlendTarget* blend_target(Blend& b, VkImage image, VkExtent2D extent) {
    for (const BlendTarget& t : b.targets)
        if (t.image == image) return &t;
    VkContext* c = vk();
    BlendTarget t;
    t.image = image;
    VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    vi.image = image;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = b.format;
    vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (vkCreateImageView(c->device, &vi, nullptr, &t.view) != VK_SUCCESS) return nullptr;
    VkFramebufferCreateInfo fi{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
    fi.renderPass = b.pass;
    fi.attachmentCount = 1;
    fi.pAttachments = &t.view;
    fi.width = extent.width;
    fi.height = extent.height;
    fi.layers = 1;
    if (vkCreateFramebuffer(c->device, &fi, nullptr, &t.framebuffer) != VK_SUCCESS) {
        vkDestroyImageView(c->device, t.view, nullptr);
        return nullptr;
    }
    b.targets.push_back(t);
    return &b.targets.back();
}
void blend_barrier(VkCommandBuffer cmd, VkImage image, VkImageLayout old_layout, VkImageLayout new_layout,
                   VkPipelineStageFlags src_stage, VkAccessFlags src_access, VkPipelineStageFlags dst_stage,
                   VkAccessFlags dst_access) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.srcAccessMask = src_access;
    b.dstAccessMask = dst_access;
    b.oldLayout = old_layout;
    b.newLayout = new_layout;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd, src_stage, dst_stage, 0, 0, nullptr, 0, nullptr, 1, &b);
}
// Draws the buffer's top-left bw x bh (drawn in window orientation, with the panel's background at
// 50% alpha) over the swapchain image, blending with the game picture underneath. The shader turns
// it when the swapchain is turned. If the framebuffer cannot be made, nothing is drawn this frame —
// there is no fallback to the copy here: the bitmap was drawn straight into the buffer, and the
// turned canvas it would need is stale.
void blend_draw(Blend& b, VkCommandBuffer cmd, const Buffer& buf, uint32_t bw, uint32_t bh, uint32_t buf_w,
                uint32_t buf_h, VkImage image, VkExtent2D extent) {
    if (!bw || !bh || b.failed || !b.pipeline) return;
    // The bitmap into the sampled image.
    if (b.image_layout == 0) {
        blend_barrier(cmd, b.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                      VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0, VK_PIPELINE_STAGE_TRANSFER_BIT,
                      VK_ACCESS_TRANSFER_WRITE_BIT);
    } else if (b.image_layout == 2) {
        blend_barrier(cmd, b.image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                      VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                      VK_ACCESS_TRANSFER_WRITE_BIT);
    }
    b.image_layout = 1;
    VkBufferImageCopy region{};
    region.bufferOffset = 0;
    region.bufferRowLength = buf_w;
    region.bufferImageHeight = buf_h;
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.imageOffset = {0, 0, 0};
    region.imageExtent = {bw, bh, 1};
    vkCmdCopyBufferToImage(cmd, buf.buffer, b.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    blend_barrier(cmd, b.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                  VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                  VK_ACCESS_SHADER_READ_BIT);
    b.image_layout = 2;
    const VkExtent2D image_extent = present_rotate::degrees() ? VkExtent2D{extent.height, extent.width} : extent;
    const BlendTarget* t = blend_target(b, image, image_extent);
    if (!t) {
        if (!b.target_logged) {
            b.target_logged = true;
            NVN_LOG("hud: sin framebuffer para la mezcla; el panel no se dibuja\n");
        }
        return;
    }
    const VkRect2D to = present_rotate::turned({{kX, kY}, {bw, bh}});
    const VkClearValue clear{};
    VkRenderPassBeginInfo bi{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
    bi.renderPass = b.pass;
    bi.framebuffer = t->framebuffer;
    bi.renderArea = to;  // just the panel: a full-screen load would read the whole picture out of memory
    bi.clearValueCount = 1;  // (ignored: the attachment loads)
    bi.pClearValues = &clear;
    vkCmdBeginRenderPass(cmd, &bi, VK_SUBPASS_CONTENTS_INLINE);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, b.pipeline);
    const VkViewport viewport{static_cast<float>(to.offset.x), static_cast<float>(to.offset.y),
                              static_cast<float>(to.extent.width), static_cast<float>(to.extent.height), 0.0f, 1.0f};
    vkCmdSetViewport(cmd, 0, 1, &viewport);
    vkCmdSetScissor(cmd, 0, 1, &to);
    const VkDescriptorImageInfo in{b.sampler, b.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet w{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    w.dstBinding = 0;
    w.descriptorCount = 1;
    w.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    w.pImageInfo = &in;
    b.push(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, b.layout, 0, 1, &w);
    // The source coordinates over the viewport (same mapping as present_rotate::draw, over the
    // panel's bw x bh inside its kStatsW x kStatsH bitmap).
    const float cw = static_cast<float>(bw) / kStatsW, ch = static_cast<float>(bh) / kStatsH;
    const int deg = present_rotate::degrees();
    float pc[6] = {0.0f, 0.0f, cw, 0.0f, 0.0f, ch};
    if (deg == 90) {
        pc[0] = 0.0f; pc[1] = ch; pc[2] = 0.0f; pc[3] = -ch; pc[4] = cw; pc[5] = 0.0f;
    } else if (deg == 270) {
        pc[0] = cw; pc[1] = 0.0f; pc[2] = 0.0f; pc[3] = ch; pc[4] = -cw; pc[5] = 0.0f;
    }
    vkCmdPushConstants(cmd, b.layout, VK_SHADER_STAGE_VERTEX_BIT, 0, 24, pc);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    vkCmdEndRenderPass(cmd);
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
        if (!mode_seen_) {  // full or compact panel, from mhr.ini (hud_mode = 1 is compact); read once
            mode_seen_ = true;
            mode_ = nnsdk::ini::number("hud_mode") >= 1.0f ? kModeCompact : kModeFull;
        }
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        gestures(extent, now);
        if (failed_) return;
        const bool bgra = format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB;
        if (!bgra && format != VK_FORMAT_R8G8B8A8_UNORM && format != VK_FORMAT_R8G8B8A8_SRGB) return;
        hud_w_ = hud_h_ = 0;  // the box drawn this frame (0: nothing on screen to tap)
        const bool stats = !NVN_FLAG("no_hud_frametime") || !NVN_FLAG("no_hud_cpu") || !NVN_FLAG("no_hud_gpu") || !NVN_FLAG("no_hud_ram") ||
                           !NVN_FLAG("no_hud_heat") || !NVN_FLAG("no_hud_shaders");
        if (!hidden_ && stats) {
            if (extent.width >= kX + kStatsW && extent.height >= kY + kStatsH &&
                reserve(uploads.counter, kStatsW, kStatsH)) {
                sample(now);
                Buffer& b = *uploads.counter;
                uint32_t bw = 0, bh = 0;
                // The blend draws the bitmap straight out of the buffer (the shader turns it when
                // the swapchain is turned); the copy turns it on the CPU first.
                const bool blend = blend_setup(g_blend, format);
                draw_stats(blend ? reinterpret_cast<Rgba*>(b.data) : canvas(b, kStatsW, kStatsH), bgra, &bw, &bh);
                if (blend) {
                    blend_draw(g_blend, cmd, b, bw, bh, kStatsW, kStatsH, image, extent);
                } else {
                    VkBufferImageCopy region{};
                    region.bufferRowLength = kStatsW;
                    region.bufferImageHeight = kStatsH;
                    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                    region.imageOffset = {kX, kY, 0};
                    region.imageExtent = {bw, bh, 1};
                    overlay_copy(cmd, b, image, region, kStatsW, kStatsH, true);
                }
            }
        } else if (!hidden_ && extent.width >= kX + kW && extent.height >= kY + kH && reserve(uploads.counter, kW, kH)) {
            Buffer& b = *uploads.counter;
            const bool blend = blend_setup(g_blend, format);
            draw(blend ? reinterpret_cast<Rgba*>(b.data) : canvas(b, kW, kH), bgra);
            if (blend) {
                blend_draw(g_blend, cmd, b, kW, kH, kW, kH, image, extent);
            } else {
                VkBufferImageCopy region{};
                region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                region.imageOffset = {kX, kY, 0};
                region.imageExtent = {kW, kH, 1};
                overlay_copy(cmd, b, image, region, kW, kH, true);
            }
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
        }
    }
    // Las filas del panel, en orden: el contador de FPS y la generación de frames siempre; el modo TV si el port lo tiene;
    // cambiar de carpeta si la app tiene pantalla de inicio.
    enum RowId { kRowFps, kRowFg, kRowTv, kRowFolder };
    static int rows(RowId* out) {
        int n = 0;
        out[n++] = kRowFps;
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
                    // A tap on the overlay itself cycles it: full -> compact -> hidden. The tap
                    // also reaches the game (the loader shares the touch, it can't be consumed),
                    // but the overlay's corner has no game function and no touch button on it.
                    if (std::abs(dx) < 32 && std::abs(dy) < 32 && on_overlay(t.x, t.y)) cycle_overlay();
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
                        RowId ids[4];
                        if (row >= 0 && row < rows(ids)) {
                            if (ids[row] == kRowFps) set_hidden(!hidden_);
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
    // Is a window pixel on the overlay box drawn last frame? The box sits at (kX, kY) in window
    // pixels whatever the rotation is (overlay_copy turns it onto the swapchain), so the test
    // needs no rotation mapping.
    bool on_overlay(int x, int y) const {
        return hud_w_ > 0 && x >= kX && y >= kY && x < kX + hud_w_ && y < kY + hud_h_;
    }
    // Full -> compact -> hidden (hidden writes fps_on = 0, so it holds at the next start; the side
    // panel's FPS row turns it back on, keeping the compact/full choice). The compact/full choice
    // itself is kept in mhr.ini as hud_mode.
    void cycle_overlay() {
        if (hidden_) return;  // nothing on screen to tap: use the side panel's FPS row
        if (mode_ == kModeFull) {
            mode_ = kModeCompact;
            nnsdk::ini::set("hud_mode", "1");
            NVN_LOG("hud: overlay resumido (toca nele para esconder)\n");
        } else {
            set_hidden(true);
            NVN_LOG("hud: overlay escondido (abre o painel lateral para voltar)\n");
        }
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
                           {"GENERAR FRAMES", "FRAME GEN", "X2 A 60 FPS", "X2 TO 60 FPS", fg_},
                           {"MODO TV", "TV MODE", "AL ABRIR LA APP", "AT NEXT START", tv_},
                           {"CAMBIAR CARPETA", "CHANGE FOLDER", "AL ABRIR LA APP", "AT NEXT START", choose_folder_}};
        RowId ids[4];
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
    // The panel: FPS big on top with the frame time next to it, a divider, then one grouped line
    // each — 1% low + GPU, CPU + RAM, heat + shaders — the dynamic-resolution level when active,
    // and a debug warning. Labels dim, values bright, so it reads at a glance; a coloured strip
    // on the left edge (the FPS colour) and a thin border make it a panel that reads over any
    // scene, bright or dark. Compact mode keeps only the FPS line and the DR line.
    // NOTE on translucency: the panel's background is 50% alpha (kBackHud) and blends with the game
    // picture on the GPU (blend_draw above: the copy path can't blend, and reading the picture back
    // to the CPU cost 17% of the presenting thread). The text, border, accent strip and divider stay
    // opaque. If the blend can't be set up on this device, the panel falls back to the opaque copy
    // and the background reads as solid dark (the compositor ignores the alpha channel).
    // bw, bh: the part of the buffer drawn.
    void draw_stats(Rgba* px, bool bgra, uint32_t* bw, uint32_t* bh) {
        if (last_real_ - text_at_ > 250000000 || !text_at_) {
            text_at_ = last_real_;
            shown_ = static_cast<int>(reals_.size() + generated_.size());
        }
        struct Seg {
            char text[32];
            Rgba color;
            int scale = 3;
        };
        struct Line {
            Seg segs[5];
            int nsegs = 0;
            int width() const {
                int w = 0;
                for (int k = 0; k < nsegs; k++) w += static_cast<int>(strlen(segs[k].text)) * 6 * segs[k].scale;
                return w;
            }
            int height() const {
                int h = 0;
                for (int k = 0; k < nsegs; k++) h = std::max(h, 7 * segs[k].scale);
                return h;
            }
        };
        Line lines[kStatsLines];
        int n = 0;
        auto next_line = [&]() -> Line* { return n < kStatsLines ? &lines[n++] : nullptr; };
        auto add = [](Line& l, const char* text, Rgba color, int scale) {
            if (l.nsegs >= 5) return;
            snprintf(l.segs[l.nsegs].text, sizeof l.segs[l.nsegs].text, "%s", text);
            l.segs[l.nsegs].color = color;
            l.segs[l.nsegs].scale = scale;
            l.nsegs++;
        };
        const int target = generated_.empty() ? 30 : 60;
        const Rgba fps_color = shown_ >= target - 1 ? kGood : shown_ >= target * 5 / 6 ? kWarn : kBad;
        const bool compact = mode_ == kModeCompact;
        char tmp[32];
        // Line 1: the FPS big, the frame time next to it (and the real count with frame generation).
        if (Line* l = next_line()) {
            snprintf(tmp, sizeof tmp, "%d", std::min(shown_, 999));
            add(*l, tmp, fps_color, 4);
            add(*l, " FPS", fps_color, 4);
            if (!NVN_FLAG("no_hud_frametime")) {
                snprintf(tmp, sizeof tmp, "  %.1f", frame_ms_);
                add(*l, tmp, kText, 3);
                add(*l, " MS", kDim, 3);
            }
            if (!generated_.empty()) {
                snprintf(tmp, sizeof tmp, "  %d REAL", static_cast<int>(reals_.size()));
                add(*l, tmp, kDim, 3);
            }
        }
        if (!compact) {
            // Line 2: the 1% low and the GPU load (each only if its own switch is on).
            if (!NVN_FLAG("no_hud_frametime") || !NVN_FLAG("no_hud_gpu")) {
                if (Line* l = next_line()) {
                    if (!NVN_FLAG("no_hud_frametime")) {
                        add(*l, "1% LOW ", kDim, 3);
                        snprintf(tmp, sizeof tmp, "%.0f", low_fps_);
                        add(*l, tmp, kText, 3);
                    }
                    if (!NVN_FLAG("no_hud_gpu")) {
                        add(*l, "  GPU ", kDim, 3);
                        if (gpu_ >= 0) {
                            snprintf(tmp, sizeof tmp, "%d%%", gpu_);
                            add(*l, tmp, gpu_ >= 95 ? kWarn : kText, 3);
                        } else {
                            add(*l, "N/A", kDim, 3);
                        }
                    }
                }
            }
            // Line 3: CPU use and memory (this process, then used/total of the phone).
            if (!NVN_FLAG("no_hud_cpu") || !NVN_FLAG("no_hud_ram")) {
                if (Line* l = next_line()) {
                    if (!NVN_FLAG("no_hud_cpu")) {
                        add(*l, "CPU ", kDim, 3);
                        if (cpu_ >= 0) {
                            snprintf(tmp, sizeof tmp, "%d%%", cpu_);
                            add(*l, tmp, cpu_ >= 85 ? kWarn : kText, 3);
                        } else {
                            add(*l, "--", kDim, 3);
                        }
                    }
                    if (!NVN_FLAG("no_hud_ram")) {
                        add(*l, "  RAM ", kDim, 3);
                        snprintf(tmp, sizeof tmp, "%.1f GB  %.1f/%.1f", ram_app_, ram_used_, ram_total_);
                        add(*l, tmp, ram_total_ > 0 && ram_used_ > ram_total_ * 0.9f ? kWarn : kText, 3);
                    }
                }
            }
            // Line 4: heat (Android's thermal headroom) and the pipelines being built.
            if (!NVN_FLAG("no_hud_heat") || !NVN_FLAG("no_hud_shaders")) {
                if (Line* l = next_line()) {
                    if (!NVN_FLAG("no_hud_heat")) {
                        const float h = nvn::thermal_headroom();
                        add(*l, "HEAT ", kDim, 3);
                        if (h >= 0.0f) {
                            snprintf(tmp, sizeof tmp, "%d%%", static_cast<int>(h * 100.0f + 0.5f));
                            add(*l, tmp, h >= 0.95f ? kBad : h >= 0.8f ? kWarn : kText, 3);
                        } else {
                            add(*l, "N/A", kDim, 3);
                        }
                    }
                    if (!NVN_FLAG("no_hud_shaders")) {
                        const int building = g_building.load(std::memory_order_relaxed);
                        add(*l, "  SHADERS ", kDim, 3);
                        snprintf(tmp, sizeof tmp, "%d", std::max(building, 0));
                        add(*l, tmp, building > 0 ? kWarn : kDim, 3);
                    }
                }
            }
        }
        // The dynamic resolution governor (window.cpp, dynres_re6): which level the game is running at, so the
        // player sees the picture is stepped down on purpose — and that the shadows are off while at 0,50x.
        if (const int level = nvn::dynres_level(); level == 75 || level == 50) {
            if (Line* l = next_line()) {
                if (level == 50) add(*l, "DR 0,50x SEM SOMBRAS", kWarn, 3);
                else add(*l, "DR 0,75x", kWarn, 3);
            }
        }
        // Debug → Detailed log or GPU breadcrumbs left on: the game runs at a third of its speed or less with either,
        // which looks like stutter and a low frame rate. Said here, so it isn't taken for the port being slow.
        if (!compact && n < kStatsLines &&
            (NVN_FLAG("verbose_log") || NVN_FLAG("breadcrumbs") || NVN_FLAG("breadcrumbs_compute") ||
             NVN_FLAG("breadcrumbs_light"))) {
            if (Line* l = next_line()) add(*l, "DEBUG ON  SLOW", kBad, 3);
        }
        // The box, sized to what the lines need: content after the accent strip, a divider under the
        // FPS line when there is more below it.
        size_t widest = 0;
        for (int k = 0; k < n; k++) widest = std::max(widest, static_cast<size_t>(lines[k].width()));
        const int content_x = kStatsPad + kAccent;
        const int w = std::min<int>(kStatsW, content_x + static_cast<int>(widest) - 4 + kStatsPad);
        const bool divider = n > 1;
        int h = kStatsPad + lines[0].height();
        int divider_y = 0;
        if (divider) {
            h += 6;
            divider_y = h;
            h += 2 + 8;
        }
        for (int k = 1; k < n; k++) {
            h += lines[k].height();
            if (k + 1 < n) h += 8;
        }
        h += kStatsPad;
        const int hh = std::min<int>(kStatsH, h);
        const auto put = [&](int x, int y, Rgba c) {
            if (x < 0 || y < 0 || x >= w || y >= hh) return;
            px[y * static_cast<int>(kStatsW) + x] = bgra ? Rgba{c.b, c.g, c.r, c.a} : c;
        };
        const auto text_at = [&](int x, int y, int scale, const char* s, Rgba c) {
            for (; *s; s++, x += 6 * scale) {
                const Glyph* g = nullptr;
                for (const Glyph& f : kFont)
                    if (f.c == *s) g = &f;
                if (!g) continue;  // (a space)
                for (int r = 0; r < 7; r++)
                    for (int b = 0; b < 5; b++)
                        if (g->rows[r] & (0x10 >> b))
                            for (int yy = 0; yy < scale; yy++)
                                for (int xx = 0; xx < scale; xx++) put(x + b * scale + xx, y + r * scale + yy, c);
            }
        };
        for (int y = 0; y < hh; y++)
            for (int x = 0; x < w; x++) put(x, y, kBackHud);
        for (int x = 0; x < w; x++) {  // the border: top, bottom, right (the left edge is the accent strip)
            put(x, 0, kEdge);
            put(x, 1, kEdge);
            put(x, hh - 2, kEdge);
            put(x, hh - 1, kEdge);
        }
        for (int y = 0; y < hh; y++) {
            put(w - 2, y, kEdge);
            put(w - 1, y, kEdge);
            for (int x = 0; x < kAccent; x++) put(x, y, fps_color);
        }
        if (divider)
            for (int x = content_x; x < w - kStatsPad; x++) {
                put(x, divider_y, kLine);
                put(x, divider_y + 1, kLine);
            }
        int y = kStatsPad;
        for (int k = 0; k < n; k++) {
            const Line& l = lines[k];
            int x = content_x;
            for (int s = 0; s < l.nsegs; s++) {
                const Seg& seg = l.segs[s];
                text_at(x, y + (l.height() - 7 * seg.scale), seg.scale, seg.text, seg.color);
                x += static_cast<int>(strlen(seg.text)) * 6 * seg.scale;
            }
            y += l.height();
            if (k == 0 && divider) y += 6 + 2 + 8;
            else if (k + 1 < n) y += 8;
        }
        *bw = static_cast<uint32_t>(w);
        *bh = static_cast<uint32_t>(hh);
        hud_w_ = w;
        hud_h_ = hh;
    }

    void draw(Rgba* px, bool bgra) {
        const auto put = [&](int x, int y, Rgba c) {
            if (x < 0 || y < 0 || x >= static_cast<int>(kW) || y >= static_cast<int>(kH)) return;
            px[y * kW + x] = bgra ? Rgba{c.b, c.g, c.r, c.a} : c;
        };
        const auto rect = [&](int x0, int y0, int w, int h, Rgba c) {
            for (int y = y0; y < y0 + h; y++)
                for (int x = x0; x < x0 + w; x++) put(x, y, c);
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
        rect(0, 0, kW, kH, kBackHud);

        // El número cambia cuatro veces por segundo, para que se pueda leer.
        if (last_real_ - text_at_ > 250000000 || !text_at_) {
            text_at_ = last_real_;
            shown_ = static_cast<int>(reals_.size() + generated_.size());
        }
        // Verde a su ritmo (30, o 60 con LSFG), amarillo si se queda corto, rojo si va mal.
        const int target = generated_.empty() ? 30 : 60;
        const Rgba color = shown_ >= target - 1 ? kGood : shown_ >= target * 5 / 6 ? kWarn : kBad;
        // The same panel look as the stats box, small: border and the FPS colour on the left edge.
        rect(0, 0, kW, 2, kEdge);
        rect(0, kH - 2, kW, 2, kEdge);
        rect(kW - 2, 0, 2, kH, kEdge);
        rect(0, 0, 4, kH, color);
        char line[8];
        snprintf(line, sizeof line, "%d", std::min(shown_, 99));
        const int width = static_cast<int>(strlen(line)) * 6 * 4 - 4;
        text((static_cast<int>(kW) - width) / 2 + 2, 3, 4, line, color);
        hud_w_ = static_cast<int>(kW);
        hud_h_ = static_cast<int>(kH);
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
    int mode_ = kModeFull;                                  // full panel or compact (mhr.ini: hud_mode)
    bool mode_seen_ = false;
    int hud_w_ = 0, hud_h_ = 0;  // the overlay box drawn last frame, in window pixels (0: nothing drawn)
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
void forget_blend_targets() { blend_drop_targets(g_blend); }
void shader_queued() { g_building.fetch_add(1, std::memory_order_relaxed); }
void shader_done() { g_building.fetch_sub(1, std::memory_order_relaxed); }
void generated_frame() { g_hud.generated_frame(); }
void record(Uploads& uploads, VkCommandBuffer cmd, VkImage image, VkExtent2D extent, VkFormat format) {
    g_hud.record(uploads, cmd, image, extent, format);
}

}  // namespace nvn::hud
