// Turbo: MH Stories 2 itself runs faster (or slower), as the speed cheats do it, not the port. The game's main object
// (sMain, its pointer at main+0x2521340 in build C91D98A546E55D5C) keeps the frame rate the game's timing is counted in
// at +0x50: 60.0. Each step's time is the frames that passed divided by it, so 120 runs everything twice as fast, 30 at
// half speed; the cheats for 1.1.0 (pointer at main+0x241EEF8) wrote 60, 90 or 120 there. Found in this build by the
// code that does that division: ldr s0, [sMain, #0x80]; ldr s1, [sMain, #0x50]; fdiv (main+0xc5b5e4 and ~240 more).
//
// On and off with host().input->turbo (the touch controls' Turbo button and the controller hotkey, both in the loader);
// how fast is mhs2.ini turbo_speed, in percent (200 when not set; 10 to 1000). Written 30 times a second while on (the
// game sets 60 again in places, as a cheat would find); 60 again once when it goes off. Nothing is written on another
// build, or while the pointer or the value don't look right.

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <thread>

#include "nnsdk/host.h"
#include "nnsdk/ini.h"
#include "nnsdk/runtime.h"

namespace {

constexpr uint8_t kBuild[8] = {0xC9, 0x1D, 0x98, 0xA5, 0x46, 0xE5, 0x5D, 0x5C};
constexpr uint64_t kMainPointer = 0x2521340;  // sMain*
constexpr uint64_t kBaseFps = 0x50;           // float, 60.0
constexpr float kNormal = 60.0f;

// The game's float, if the pointer is there and the value is one of ours or the game's
float* base_fps() {
    const NnsdkHost& h = nnsdk::host();
    if (!h.main_base) return nullptr;
    uint64_t object = 0;
    memcpy(&object, h.main_base + kMainPointer, sizeof object);
    if (object < 0x10000 || (object & 3)) return nullptr;
    float* f = reinterpret_cast<float*>(object + kBaseFps);
    const float v = *f;
    if (!(v >= 5.0f && v <= 700.0f)) return nullptr;
    return f;
}

// mhs2.ini turbo_speed, read again when the file changes
int turbo_percent() {
    static long long stamp_seen = -1;
    static int percent = 200;
    const long long stamp = nnsdk::ini::stamp();
    if (stamp != stamp_seen) {
        stamp_seen = stamp;
        const nnsdk::ini::Values values = nnsdk::ini::read();
        const auto it = values.find("turbo_speed");
        const int v = it == values.end() ? 200 : atoi(it->second.c_str());
        percent = v >= 10 && v <= 1000 ? v : 200;
    }
    return percent;
}

void speed_thread() {
    const NnsdkHost& h = nnsdk::host();
    if (memcmp(h.main_build_id, kBuild, sizeof kBuild) != 0) {
        printf("[turbo] not build C91D98A546E55D5C: turbo off\n");
        return;
    }
    NnsdkInput* in = h.input;
    if (!in) return;
    bool was_on = false;
    int logged = 0;
    for (;;) {
        const bool on = in->turbo.load(std::memory_order_relaxed) != 0;
        if (on || was_on) {
            const int percent = on ? turbo_percent() : 100;
            if (float* f = base_fps()) {
                *f = kNormal * static_cast<float>(percent) / 100.0f;
                if (on != was_on || percent != logged) {
                    printf("[turbo] %s (%d %%)\n", on ? "on" : "off", percent);
                    logged = percent;
                }
                was_on = on;
            }
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(33));
    }
}

}  // namespace

namespace nnsdk {
void start_game_speed() {
    static std::once_flag once;
    std::call_once(once, [] { std::thread(speed_thread).detach(); });
}
}  // namespace nnsdk
