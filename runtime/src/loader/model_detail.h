#pragma once
// Settings → Graphics → Model detail distance: how far from the camera MH Stories 2's models keep their full detail
// before they switch to their middle and low LODs (model_detail.cpp). MT Framework has no other distance limit on its
// models (they're streamed with the area and culled by the camera's view), so this is its render distance.

struct Module;

namespace model_detail {

// Before the game starts. Reads lod_x05 / lod_x08 / lod_x16 / lod_x2 / lod_x4 from mhs2.ini (or the old empty files);
// none: the game's own distances. Changed while it runs: the next start.
void configure(Module& main);

}  // namespace model_detail
