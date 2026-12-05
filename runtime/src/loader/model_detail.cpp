// See model_detail.h. MH Stories 2 1.5.2: uModel (the base of every model; its properties are registered at
// main+0x1011680) has mLODLowDist at +0x198 and mLODMidDist at +0x19c, and its LOD type in bits 41-44 of +0x140 (a
// negative type: by distance). Each place that picks the LOD by distance does the same:
//
//     fcvtzs wA, s0                   (s0: the model's distance from the camera; truncated to whole units)
//     ldr    sB, [xC, #0x198]         (mLODLowDist)
//     scvtf  s0, wA
//     fcmp   sB, s0 / b.pl  ->  low LOD (4) when farther, else  ldr [xC, #0x19c] / fcmp / csinc  ->  middle (2) or full (1)
//
// Nine copies (uModel's draw and its shadow/cull passes, and the model classes built on it), all found by that
// pattern. Here the distance is divided by the chosen share before the comparisons instead of truncated:
//
//     fmov   sB, #share          (0.25, 0.5, 0.75, 1.5, 2: all fmov immediates)
//     fdiv   s0, s0, sB
//     ldr    sB, [xC, #0x198]
//
// s0 is only overwritten after the choice at every site, sB is reloaded right after, and wA was only the truncated
// copy. 50 %: the full model reaches half as far (cheaper); 200 %: twice as far.
//
// And main+0x10fa590, the helper that answers the LOD for a distance passed as an integer (w1). Its 16 instructions are
// rewritten without branches between the two comparisons, which frees room for the division (its "fixed LOD type"
// return keeps its value: the tbz goes straight to the ret).

#include "loader/model_detail.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>

#include "loader/nso.h"
#include "nnsdk/ini.h"

namespace model_detail {
namespace {

constexpr uint32_t kLdrLow = 0xBD400000u | (0x198u / 4) << 10;  // ldr sB, [xC, #0x198] (B and C or'ed in)

constexpr uint32_t kSites[] = {0xec79e4, 0x1014db8, 0x101543c, 0x10a5008, 0x10b4370,
                               0x10b4c10, 0x10b52e0, 0x10f9e04, 0x11fd210};

constexpr uint32_t kHelper = 0x10fa590;
constexpr uint32_t kHelperOriginal[16] = {
    0xF9415008,  // ldr x8, [x0, #0x2a0]
    0xF940A109,  // ldr x9, [x8, #0x140]
    0x9369B120,  // sbfx x0, x9, #41, #4
    0x37F80040,  // tbnz w0, #31, +8
    0xD65F03C0,  // ret
    0x1E220020,  // scvtf s0, w1
    0xBD419901,  // ldr s1, [x8, #0x198]
    0x1E202020,  // fcmp s1, s0
    0x54000065,  // b.pl +12
    0x321E03E0,  // orr w0, wzr, #4
    0xD65F03C0,  // ret
    0xBD419D01,  // ldr s1, [x8, #0x19c]
    0x321F03E8,  // orr w8, wzr, #2
    0x1E202020,  // fcmp s1, s0
    0x1A9F4500,  // csinc w0, w8, wzr, mi
    0xD65F03C0,  // ret
};

// The 8 bits of fmov's immediate for value, if it has one (±n/16 · 2^r, n 16..31, r -3..4).
bool fmov_imm8(float value, uint32_t* imm8) {
    for (uint32_t i = 0; i < 256; i++) {
        const uint32_t a = i >> 7 & 1, b = i >> 6 & 1, cd = i >> 4 & 3, efgh = i & 15;
        const uint32_t exponent = (b ? 0u : 0x80u) | (b ? 0x7Cu : 0u) | cd;
        const uint32_t bits = a << 31 | exponent << 23 | efgh << 19;
        float f;
        memcpy(&f, &bits, sizeof f);
        if (f == value) {
            *imm8 = i;
            return true;
        }
    }
    return false;
}

constexpr uint32_t fmov_s(unsigned rd, uint32_t imm8) { return 0x1E201000u | imm8 << 13 | rd; }
constexpr uint32_t fdiv_s(unsigned rd, unsigned rn, unsigned rm) { return 0x1E201800u | rm << 16 | rn << 5 | rd; }

// The share of the game's distances (Settings → Graphics → Render distance, as the MH Rise port's)
float chosen_share() {
    if (nnsdk::ini::on("lod_25")) return 0.25f;
    if (nnsdk::ini::on("lod_50")) return 0.5f;
    if (nnsdk::ini::on("lod_75")) return 0.75f;
    if (nnsdk::ini::on("lod_150")) return 1.5f;
    if (nnsdk::ini::on("lod_200")) return 2.0f;
    return 1.0f;
}

}  // namespace

void configure(Module& main) {
    const float share = chosen_share();
    if (share == 1.0f) return;
    uint32_t imm8 = 0;
    if (!fmov_imm8(share, &imm8)) return;
    auto* text = reinterpret_cast<uint32_t*>(main.addr(main.seg_off[0]));
    const size_t words = main.seg_size[0] / 4;

    // All of them checked first: another version of the game, nothing touched
    for (uint32_t site : kSites) {
        const size_t i = site / 4;
        if (i + 3 > words) return (void)printf("[detail] main+%#x out of the code: model distances unchanged\n", site);
        const uint32_t cvt = text[i], ldr = text[i + 1], back = text[i + 2];
        const uint32_t a = cvt & 31;
        if ((cvt & ~31u) != 0x1E380000u || (ldr & 0xFFFFFC00u) != kLdrLow || back != (0x1E220000u | a << 5)) {
            printf("[detail] main+%#x isn't the known LOD choice: model distances unchanged\n", site);
            return;
        }
    }
    if (kHelper / 4 + 16 > words || memcmp(&text[kHelper / 4], kHelperOriginal, sizeof kHelperOriginal) != 0) {
        printf("[detail] main+%#x isn't the known LOD helper: model distances unchanged\n", kHelper);
        return;
    }

    for (uint32_t site : kSites) {
        const size_t i = site / 4;
        const uint32_t ldr = text[i + 1];
        const unsigned b = ldr & 31;
        text[i] = fmov_s(b, imm8);       // fmov sB, #share
        text[i + 1] = fdiv_s(0, 0, b);   // fdiv s0, s0, sB
        text[i + 2] = ldr;               // ldr  sB, [xC, #0x198]
    }
    uint32_t* h = &text[kHelper / 4];
    // h[0..2] stay: ldr x8, ldr x9, sbfx x0 (the fixed type, returned as it is)
    h[3] = 0xB6000000u | (44u - 32u) << 19 | (15u - 3u) << 5 | 9u;  // tbz x9, #44, h[15] (the type isn't negative)
    h[4] = fmov_s(1, imm8);                                       // fmov s1, #share
    h[5] = 0x1E220020u;                                           // scvtf s0, w1
    h[6] = fdiv_s(0, 0, 1);                                       // fdiv s0, s0, s1
    h[7] = 0xBD419901u;                                           // ldr s1, [x8, #0x198]   (low)
    h[8] = 0xBD419D02u;                                           // ldr s2, [x8, #0x19c]   (middle)
    h[9] = 0x321F03E9u;                                           // orr w9, wzr, #2
    h[10] = 0x1E202040u;                                          // fcmp s2, s0
    h[11] = 0x1A800400u | 31u << 16 | 4u << 12 | 9u << 5 | 9u;    // csinc w9, w9, wzr, mi  (2 farther, else 1)
    h[12] = 0x321E03EAu;                                          // orr w10, wzr, #4
    h[13] = 0x1E202020u;                                          // fcmp s1, s0
    h[14] = 0x1A800000u | 9u << 16 | 4u << 12 | 10u << 5 | 0u;    // csel w0, w10, w9, mi  (4 farther than low)
    h[15] = 0xD65F03C0u;                                          // ret
    printf("[detail] render distance %.0f %% (model LOD distances; the distance is divided by %.2f at %zu sites and "
           "main+%#x)\n", share * 100, share, sizeof kSites / sizeof kSites[0], kHelper);
}

}  // namespace model_detail
