#pragma once
// Playback state shared between the video decoders (movie.cpp) and the present (window.cpp).
// Zoom fix (2026-12-05): the game draws movies fullscreen in the 1280x720 output, but the window
// crop is the 3D scene's 960x540 region, so the logo video was cropped to its top-left corner and
// stretched. The present shows the whole output while a video decoder is playing.
//
// NOTE on the namespace: this is top-level ::movie, NOT nnsdk::movie. movie.cpp opens
// `namespace nnsdk {` only for one forward declaration (game_to_host_path) and closes it right
// away, so everything below — Decoder, this counter, video_playing() — lives in ::movie, the
// same namespace the game itself uses. Getting this wrong broke two builds: #53/#54 failed at
// link ("undefined symbol: nnsdk::movie::video_playing()") because movie.cpp defined
// ::movie::video_playing(), and #55 failed at compile (undeclared g_video_playing in movie.cpp)
// because the first version of this header declared nnsdk::movie::g_video_playing.
//
// Defined inline here (C++17) so no translation unit has to export the symbol.
#include <atomic>

namespace movie {
// Video decoders currently playing (Start called, not yet Stop/destroyed/re-configured).
// Only video decoders count (audio ones have video == false). This is separate from g_live,
// which only ever holds hardware decoders — the logo video decodes by software (FFmpeg) and
// never enters it. One instance program-wide (C++17 inline variable).
inline std::atomic<int> g_video_playing{0};
inline bool video_playing() { return g_video_playing.load(std::memory_order_relaxed) > 0; }
}  // namespace movie
