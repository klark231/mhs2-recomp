// MH Stories 2: the 3D scene's resolution (Settings → Display → Resolution). Experimental.
//
// The game draws its scene into part of its full-size targets: 900x540 of 1280x720 in handheld mode (1350x810 of
// 1920x1080 docked), 0.703125 of the width and 0.75 of the height. Searching its writable data for those factors (the
// [res probe] round of 2026-12-04) found one table: 17 floats of 0.703125, 8 bytes apart, at main+0x24082a8 (version
// 1.5.2). The float after each is read here too: if all 17 are the same height factor, the table is 17 (width, height)
// pairs, likely one per quality step of the game's own dynamic resolution, all set to the same value.
//
// What this does, once per presented frame: every pair gets the factors of the chosen base resolution, times the
// dynamic resolution step. Nothing is written while the settings are the game's own (540p, dynamic resolution off), and
// the game's values go back when they return to it. The game may read the table only when it makes its targets (an area
// load) or every frame: log.txt tells ("scene viewport now WxH", res_probe.h).
//
// Base resolution: <datos>/resolution_240 .. resolution_648 (the scene's height, same 5:3 shape as the game's: 400x240 ..
// 1080x648 in handheld), resolution_720 (the whole 1280x720 target: no scaling inside the game). Docked mode keeps the
// same factors, so the same steps of its larger targets.
// Dynamic resolution: dynres_standard (down to 73 % of the base), dynres_wide (down to 50 %); without them, off. The
// regulator is MH Rise's (window.cpp, dynamic_resolution): down a step when the last 8 frames average over 91 % of the
// frame time or two pass it (at least half a second after the last change, and only if the CPU side fits: lowering the
// resolution doesn't help a CPU-bound frame); up after 3 s if the worst of those 90 frames, scaled by the pixels of the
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

namespace nvn {
bool game_gpu_frame(uint64_t& serial, int64_t& ns);  // (commands.h)
uint64_t last_frame_run_ns();
namespace {

constexpr size_t kTable = 0x24082a8;  // 17 x {float width factor, float ?}, 8 bytes apart
constexpr int kEntries = 17;
constexpr float kGameWidth = 0.703125f;  // 900 / 1280, 1350 / 1920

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

}  // namespace

// From the presenting thread, once a frame. period_ns: the frame's time budget.
void scene_resolution(int64_t period_ns) {
    SceneResolution& s = g_scene;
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
    static int changes = 0;
    if (changes++ < 60)
        NVN_LOG("scene resolution: factors %.4f x %.4f (handheld scene ~%dx%d, docked ~%dx%d)%s\n", w, h,
                static_cast<int>(std::lround(1280 * w)), static_cast<int>(std::lround(720 * (s.pairs ? h : s.game_h))),
                static_cast<int>(std::lround(1920 * w)), static_cast<int>(std::lround(1080 * (s.pairs ? h : s.game_h))),
                games_own ? " (the game's own again)" : "");
}

}  // namespace nvn
