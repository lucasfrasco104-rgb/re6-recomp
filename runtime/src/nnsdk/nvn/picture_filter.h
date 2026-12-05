#pragma once
// The picture filters at present (shaders/picture_filter.comp), from the settings menu's Graphics & Audio > Filters, live:
//  - ps1_filter: the PS1 look (a ~240-line grid of big pixels, 15-bit colour with an ordered dither, a CRT's saturation);
//    ps1_scanlines: dark lines between the 240;
//  - vhs_filter: the picture as a tape of it on a TV (shaders/picture_vhs.comp): about 480 lines, soft luma with a halo
//    beside edges, smeared chroma, tape noise and lines that wobble. It takes the PS1 look's place while both are on;
//  - the colour filter: color_hue (-180..180 degrees), color_saturation, color_temperature, color_tint, color_contrast,
//    color_brightness (-100..100 each), numbers in mhr.ini.
// With any of them on, the game's picture goes through one compute pass. Before B4 (2026-12-05) that pass
// went straight to the window with a linear upscale and FSR was left out meanwhile — and at DR 0.50x the
// filter is always on (the white fix forces contrast +10), so the washed image never got EASU+RCAS.
// Now record_chained() runs the filter at the source's own size and the caller upscales it with FSR
// (filter -> EASU -> RCAS -> swapchain); record() below is still the fallback when FSR can't run.

#include "nnsdk/nvn/vk.h"

namespace nvn::picture_filter {

// Any filter on (the settings, read again once a second)
bool active();

// Like fsr::record: src (a sampled view in GENERAL of src_extent), its part viewport from 0,0, into dst (a swapchain image
// in TRANSFER_DST_OPTIMAL) at dst_offset, dst_extent big. false if it can't (the caller blits as before).
bool record(VkCommandBuffer cmd, VkImageView src, VkExtent2D src_extent, VkExtent2D viewport, VkImage dst,
            VkFormat dst_format, VkExtent2D dst_extent, VkOffset2D dst_offset);

// Runs the same filter into an internal image at the source's own size (src_extent) and returns its view, so
// the caller can upscale it with FSR afterwards instead of the filter's own linear upscale. The view stays
// valid until the next present (same lifetime rules as the images fsr::record reads). Null if it can't: no
// filter on, VHS on (it keeps its 480-line path through record(), its look depends on that size), no memory,
// or the source changed size since the chained image was made (then record() above still runs). The caller
// must pass the returned view to fsr::record with src_extent and the same viewport it passed here.
VkImageView record_chained(VkCommandBuffer cmd, VkImageView src, VkExtent2D src_extent, VkExtent2D viewport);

void release_if_resized(VkExtent2D output);

}  // namespace nvn::picture_filter
