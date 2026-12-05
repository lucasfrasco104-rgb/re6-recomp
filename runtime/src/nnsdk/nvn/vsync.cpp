// VSync del display, vía AChoreographer (Android 4.1+, NDK): el ritmo por software de present()
// (window.cpp) duerme hasta `next`, y `next` se acumula periodo a periodo — con el tiempo se
// descoloca del vsync real y el present cae a veces un vsync tarde (un frame de 50 ms donde tocaban
// 33,3). Con la fase del vsync medida, present() acerca `next` a la rejilla del vsync (como mucho
// medio vsync, sin cambiar la cadencia). Todo por dlopen/dlsym, como perf_hint.cpp: sin
// AChoreographer no pasa nada y el ritmo queda como antes.
// El tiempo del Choreographer es CLOCK_MONOTONIC, el mismo que std::chrono::steady_clock en Android,
// así que los dos se pueden comparar en ns.
// <datos>/no_vsync (en vivo): no se mide (el ritmo queda como antes).
#include <dlfcn.h>
#include <pthread.h>
#include <time.h>

#include <atomic>
#include <thread>

#include "nnsdk/nvn/commands.h"
#include "nnsdk/nvn/flags.h"
#include "nnsdk/nvn/nvn.h"

namespace nvn {

namespace {

struct AChoreographer;
struct ALooper;

struct VsyncApi {
    AChoreographer* (*get_instance)() = nullptr;
    void (*post_frame_callback)(AChoreographer*, void (*)(int64_t, void*), void*) = nullptr;
    ALooper* (*looper_prepare)(int) = nullptr;
    int (*looper_poll)(int, int*, int*, void**) = nullptr;
    bool ok = false;
};

const VsyncApi& vsync_api() {
    static const VsyncApi api = [] {
        VsyncApi a;
        void* lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
        if (lib) {
            a.get_instance = reinterpret_cast<decltype(a.get_instance)>(dlsym(lib, "AChoreographer_getInstance"));
            a.post_frame_callback =
                reinterpret_cast<decltype(a.post_frame_callback)>(dlsym(lib, "AChoreographer_postFrameCallback"));
            a.looper_prepare = reinterpret_cast<decltype(a.looper_prepare)>(dlsym(lib, "ALooper_prepare"));
            a.looper_poll = reinterpret_cast<decltype(a.looper_poll)>(dlsym(lib, "ALooper_pollAll"));
        }
        a.ok = a.get_instance && a.post_frame_callback && a.looper_prepare && a.looper_poll;
        NVN_LOG("vsync (Choreographer): %s\n", a.ok ? "yes" : "no");
        return a;
    }();
    return api;
}

std::atomic<int64_t> g_last_vsync{0}, g_vsync_period{0};
AChoreographer* g_choreographer = nullptr;

void frame_callback(int64_t frame_ns, void*) {
    const int64_t prev = g_last_vsync.exchange(frame_ns, std::memory_order_relaxed);
    if (prev > 0) {
        const int64_t p = frame_ns - prev;
        if (p > 5'000'000 && p < 50'000'000) g_vsync_period.store(p, std::memory_order_relaxed);
    }
    const VsyncApi& a = vsync_api();
    if (g_choreographer && a.post_frame_callback) a.post_frame_callback(g_choreographer, frame_callback, nullptr);
}

void vsync_thread() {
    pthread_setname_np(pthread_self(), "VSync");
    const VsyncApi& a = vsync_api();
    if (!a.ok) return;
    a.looper_prepare(1);  // ALOOPER_PREPARE_ALLOW_NON_CALLBACKS: un looper propio para este hilo
    g_choreographer = a.get_instance();
    if (!g_choreographer) return;
    a.post_frame_callback(g_choreographer, frame_callback, nullptr);
    for (;;) a.looper_poll(-1, nullptr, nullptr, nullptr);  // (los callbacks del Choreographer llegan aquí)
}

void ensure_vsync_thread() {
    static const bool started = [] {
        std::thread([] { vsync_thread(); }).detach();
        return true;
    }();
    (void)started;
}

int64_t now_monotonic_ns() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t{ts.tv_sec} * 1'000'000'000 + ts.tv_nsec;
}

}  // namespace

int64_t vsync_last_ns() {
    ensure_vsync_thread();
    if (NVN_FLAG("no_vsync")) return 0;
    const int64_t last = g_last_vsync.load(std::memory_order_relaxed);
    if (last <= 0 || now_monotonic_ns() - last > 500'000'000) return 0;  // (sin medida reciente: en segundo plano)
    return last;
}

int64_t vsync_period_ns() {
    if (vsync_last_ns() == 0) return 0;
    const int64_t p = g_vsync_period.load(std::memory_order_relaxed);
    return (p > 5'000'000 && p < 50'000'000) ? p : 0;
}

}  // namespace nvn
