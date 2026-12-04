// MH Stories 2: the 3D scene's resolution (Settings → Display → Resolution).
//
// The game has its own dynamic resolution, built into its renderer (version 1.5.2, main):
//  - 17 quality levels. A level's size is the target's full size times a (width, height) factor pair from a table:
//    main+0x24082a8 for the scene (17 x {0.703125, 0.75}: 900x540 of 1280x720 handheld, 1350x810 of 1920x1080 docked),
//    main+0x2408330 for its half-size targets. Every level holds the same pair, so in practice it never changes.
//    (The sizes are worked out at main+0x138ce50, which reads the table each time; main+0xabcb30 picks it.)
//  - The renderer (the object at *(main+0x2521bb0)) remakes its scaled targets at main+0x138d3c0 when its level changes
//    or when the byte at +0x10a341d is set (checked each frame at main+0x1386738, while the scaling at +0x10a3418 is on).
// So writing the table alone does nothing until the targets are remade: that's what the byte is for. After each change
// of the factors, the table gets the new pair in every level and the byte asks the game to remake its targets, on its
// own thread, the same way its level changes do. Code words at those addresses are checked first: another version of
// the game gets nothing written.
//
// Base resolution: <datos>/resolution_240 .. resolution_648 (the scene's height, the game's own 5:3 shape: 400x240 ..
// 1080x648 in handheld), resolution_720 (the whole 1280x720 target). Docked mode keeps the same factors, so the same
// steps of its larger targets.
// Dynamic resolution: dynres_standard (down to 73 % of the base), dynres_wide (down to 50 %); without them, off. The
// regulator is MH Rise's (window.cpp, dynamic_resolution): down a step when the last 8 frames average over 91 % of the
// frame time or two pass it (at least 15 frames after the last change, and only if the CPU side fits: lowering the
// resolution doesn't help a CPU-bound frame); up after 90 frames if the worst of them, scaled by the pixels of the
// step above, fits in 78 %.

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <iterator>

#include "nnsdk/host.h"
#include "nnsdk/runtime.h"
#include "nnsdk/nvn/flags.h"
#include "nnsdk/nvn/nvn.h"
#include "nnsdk/nvn/res_probe.h"

namespace nvn {
bool game_gpu_frame(uint64_t& serial, int64_t& ns);  // (commands.h)
uint64_t last_frame_run_ns();
namespace {

constexpr size_t kTable = 0x24082a8;  // 17 x {float width factor, float ?}, 8 bytes apart
constexpr int kEntries = 17;
constexpr float kGameWidth = 0.703125f;  // 900 / 1280, 1350 / 1920
constexpr size_t kRendererPtr = 0x2521bb0;   // the renderer object's pointer
constexpr size_t kScalingOn = 0x10a3418;     // (renderer) its scaled targets are in use
constexpr size_t kRemake = 0x10a341d;        // (renderer) remake the scaled targets next frame
constexpr size_t kLevel = 0x10a342c;         // (renderer) current level
// Code that must be there: the check of kRemake (main+0x1386738) and the table read (main+0x138cebc)
constexpr struct { size_t at; uint32_t word; } kCode[] = {
    {0x1386738, 0x528683a8}, {0x138673c, 0x72a02148}, {0x1386740, 0x38686a68}, {0x138cebc, 0xf86b788a}, {0x138ced8, 0x8b0b0d49}};

constexpr float kStandard[] = {1.0f, 0.93334f, 0.86667f, 0.80001f, 0.73334f};
constexpr float kWide[] = {1.0f, 0.9375f, 0.875f, 0.8125f, 0.75f, 0.6875f, 0.625f, 0.5625f, 0.5f};

struct SceneResolution {
    bool checked = false, known = false, pairs = false;
    float game_w = kGameWidth, game_h = 0;  // the game's own values, read before the first write
    bool written = false;                   // the table holds our values
    float last_w = 0, last_h = 0;
    int level = 0, since_change = 1000;
    int64_t samples[90] = {};
    int count = 0, next = 0;
    uint64_t serial = 0;
    int logged = 0;
    bool remake = false;  // a remake is still to be asked for (no renderer yet)
    int remakes = 0;
};
SceneResolution g_scene;

volatile float* table() {
    const uint8_t* base = nnsdk::host().main_base;
    if (!base || nnsdk::host().main_size < kTable + kEntries * 8) return nullptr;
    return reinterpret_cast<volatile float*>(const_cast<uint8_t*>(base) + kTable);
}

bool check(SceneResolution& s) {
    if (s.checked) return s.known;
    s.checked = true;
    volatile float* t = table();
    if (!t) {
        NVN_LOG("scene resolution: main too small for the table: off\n");
        return false;
    }
    for (const auto& c : kCode) {
        uint32_t word;
        memcpy(&word, nnsdk::host().main_base + c.at, 4);
        if (word != c.word) {
            NVN_LOG("scene resolution: main+0x%zx is %08x, not %08x: not version 1.5.2: off\n", c.at, word, c.word);
            return false;
        }
    }
    bool widths = true, same_second = true;
    for (int i = 0; i < kEntries; i++) {
        widths &= t[2 * i] == kGameWidth;
        same_second &= t[2 * i + 1] == t[1];
    }
    char text[400];
    int at = snprintf(text, sizeof text, "scene resolution: table at main+0x%zx:", kTable);
    for (int i = 0; i < kEntries && at < static_cast<int>(sizeof text) - 24; i++)
        at += snprintf(text + at, sizeof text - at, " %.6g/%.6g", t[2 * i], t[2 * i + 1]);
    NVN_LOG("%s\n", text);
    if (!widths) {
        NVN_LOG("scene resolution: not the table of version 1.5.2 (no 0.703125 in every entry): off\n");
        return false;
    }
    s.game_h = t[1];
    s.pairs = same_second && s.game_h > 0.3f && s.game_h <= 1.0f;
    NVN_LOG("scene resolution: %s\n", s.pairs ? "width/height pairs: both factors are set"
                                             : "the second value isn't a height factor: only the width is set");
    s.known = true;
    return true;
}

// The base resolution's factors (width, height) of the full target; the game's own: 0.703125 x 0.75
void base_factors(const SceneResolution& s, float& w, float& h) {
    w = s.game_w, h = s.game_h;
    if (NVN_FLAG("resolution_720")) {
        w = h = 1.0f;
        return;
    }
    // (NVN_FLAG wants a literal: one per line)
    const int height = NVN_FLAG("resolution_240") ? 240 : NVN_FLAG("resolution_360") ? 360 : NVN_FLAG("resolution_432") ? 432
                     : NVN_FLAG("resolution_480") ? 480 : NVN_FLAG("resolution_576") ? 576 : NVN_FLAG("resolution_648") ? 648
                     : 540;
    if (height == 540) return;
    const float f = height / 540.0f;
    w = std::min(1.0f, s.game_w * f), h = std::min(1.0f, s.game_h * f);
}

uint8_t* renderer() {
    uintptr_t p;
    memcpy(&p, nnsdk::host().main_base + kRendererPtr, sizeof p);
    return reinterpret_cast<uint8_t*>(p);
}

// Asks the game to remake its scaled targets (with the table as it is now). Before the renderer exists there's nothing
// to remake: it makes them from the table in the first place.
void ask_remake(SceneResolution& s) {
    uint8_t* r = renderer();
    if (!r) {
        s.remake = true;
        return;
    }
    volatile uint8_t* on = r + kScalingOn;
    volatile uint8_t* remake = r + kRemake;
    if (*on > 1) {  // (a bool: anything else means this isn't the object it should be)
        static bool told = false;
        if (!told) {
            NVN_LOG("scene resolution: renderer+0x%zx is %u, not a bool: no remake\n", kScalingOn, static_cast<unsigned>(*on));
            told = true;
        }
        s.remake = false;
        return;
    }
    *remake = 1;
    s.remake = false;
    if (s.remakes++ < 40)
        NVN_LOG("scene resolution: remaking the scaled targets (scaling %s, level %u)\n", *on ? "on" : "off (the game's own: full size)",
                static_cast<unsigned>(*reinterpret_cast<volatile uint32_t*>(r + kLevel)));
}

}  // namespace

// From the presenting thread, once a frame. period_ns: the frame's time budget.
void scene_resolution(int64_t period_ns) {
    SceneResolution& s = g_scene;
    res_probe::census_tick();
    if (!check(s)) return;
    volatile float* t = table();
    const bool wide = NVN_FLAG("dynres_wide"), standard = !wide && NVN_FLAG("dynres_standard");
    const float* rates = wide ? kWide : kStandard;
    const int levels = wide ? static_cast<int>(std::size(kWide)) : static_cast<int>(std::size(kStandard));
    if (!wide && !standard) {
        s.level = 0, s.count = s.next = 0, s.since_change = 1000;
    } else {
        s.level = std::min(s.level, levels - 1);
        int64_t gpu = 0;
        if (nvn::game_gpu_frame(s.serial, gpu) && gpu > 0) {
            const double budget = static_cast<double>(period_ns);
            gpu = std::min<int64_t>(gpu, static_cast<int64_t>(1.5 * budget));  // (a hitch isn't the scene's load)
            s.samples[s.next] = gpu;
            s.next = (s.next + 1) % 90;
            s.count = std::min(s.count + 1, 90);
            s.since_change++;
            auto last = [&](int k) { return s.samples[(s.next - 1 - k + 180) % 90]; };
            int level = s.level;
            if (s.count >= 8 && s.since_change >= 15 && level + 1 < levels) {
                double sum = 0;
                int over = 0;
                for (int k = 0; k < 8; k++) sum += last(k), over += last(k) > budget;
                const bool cpu_fits = nvn::last_frame_run_ns() < 0.85 * budget;
                if ((sum / 8 > 0.91 * budget || over >= 2) && cpu_fits) level++;
            }
            if (level == s.level && s.count >= 90 && s.since_change >= 90 && level > 0) {
                int64_t worst = 0;
                for (int k = 0; k < 90; k++) worst = std::max(worst, last(k));
                const double up = static_cast<double>(rates[level - 1]) / rates[level];
                if (worst * up * up < 0.78 * budget) level--;
            }
            if (level != s.level) {
                if (s.logged++ < 40)
                    NVN_LOG("dynamic resolution: x%.3f -> x%.3f, game GPU %.1f ms of %.1f\n", rates[s.level], rates[level],
                            gpu / 1e6, budget / 1e6);
                s.level = level;
                s.since_change = 0;
            }
        }
    }
    float w, h;
    base_factors(s, w, h);
    const float rate = (wide || standard) ? rates[s.level] : 1.0f;
    w *= rate, h *= rate;
    const bool games_own = w == s.game_w && h == s.game_h;
    if (s.remake) ask_remake(s);
    if (games_own && !s.written) return;  // (nothing of ours there: leave the game's table alone)
    if (w == s.last_w && h == s.last_h && s.written) {
        // Still ours? If the game rewrote it, that's news (it keeps the table up to date itself).
        if (t[0] != w) {
            static int told = 0;
            if (told++ < 4) NVN_LOG("scene resolution: the game rewrote the table (%.6g): writing ours again\n", t[0]);
        } else {
            return;
        }
    }
    for (int i = 0; i < kEntries; i++) {
        t[2 * i] = w;
        if (s.pairs) t[2 * i + 1] = h;
    }
    s.written = !games_own;
    s.last_w = w, s.last_h = h;
    ask_remake(s);
    res_probe::census_after_change();
    static int changes = 0;
    if (changes++ < 60)
        NVN_LOG("scene resolution: factors %.4f x %.4f (handheld scene ~%dx%d, docked ~%dx%d)%s\n", w, h,
                static_cast<int>(std::lround(1280 * w)), static_cast<int>(std::lround(720 * (s.pairs ? h : s.game_h))),
                static_cast<int>(std::lround(1920 * w)), static_cast<int>(std::lround(1080 * (s.pairs ? h : s.game_h))),
                games_own ? " (the game's own again)" : "");
}

}  // namespace nvn
