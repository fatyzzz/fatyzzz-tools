// Runtime map builder for the Beats+ engine mod (fatyzzz-engine): builds, inside the engine process (or offline from
// the binary on disk), the same map tools/genmap.py writes from specs/fatyzzz-engine.json, for an engine build that
// has no shipped map. macOS arm64 only.
//
// Where genmap.py takes field offsets from the spec and checks their evidence patterns, this derives every offset
// from the instruction that accesses it (rules in runtime_map.cpp, "fields"), then writes the evidence patterns for
// the derived offsets. The result goes through nm::Map::parse + nm::apply like a shipped map, and the caller compares
// the derived offsets with the ones its code was compiled for. Anything short of a unique answer is a problem;
// any problem means no map.
//
// Load time only (it allocates and scans the image); never on the audio thread.
#pragma once

#include <string>
#include <utility>
#include <vector>

#include "native_maps.h"

namespace nm {

// What goes into the map's "engine" block. Empty strings: unknown (version "unknown", sha256 left out of the key).
struct EngineId {
    std::string bitwig_version, sha256;
};

using Offsets = std::vector<std::pair<std::string, uint64_t>>;  // field name -> offset, in spec order

struct BuildResult {
    std::string json;          // the map text, formatted like genmap.py (json.dumps indent 2, trailing newline)
    std::string key;           // "macos-<version>-arm64"
    Offsets fields;            // derived offsets (all 21 on success)
    uint64_t vtable = 0, render = 0, reset = 0, fetch = 0, writer = 0;  // addresses in the image's view
    double ms = 0;             // time spent building (not checking)
};

// Builds the map for e's image. expect (optional): offsets the caller's code was compiled for; a derived offset that
// differs is a problem. budget_ms: give up (problem) once building takes longer. True only with zero problems.
bool build_engine_map(const Engine &e, const EngineId &id, BuildResult *out, std::vector<std::string> *problems,
                      const Offsets *expect = nullptr, double budget_ms = 50);

// Builds, then checks the text the way a shipped map is checked (Map::parse + apply, all-or-nothing).
bool build_and_check(const Engine &e, const EngineId &id, BuildResult *out, Resolved *res,
                     std::vector<std::string> *problems, const Offsets *expect = nullptr, double budget_ms = 50);

// The loader's choice for this engine, first that passes in full:
//   1. shipped: a map in maps_dir for macos/arm64 whose uuid is the image's (checked by apply),
//   2. cache:   cache_dir/<UUID>.json written by an earlier runtime build (checked by apply),
//   3. runtime: build_and_check(), then the text is written to cache_dir/<UUID>.json (tmp + rename).
// Every candidate must also have the expected field offsets. log gets one line per step for the caller's log.
struct Selected {
    std::string source, file, key;  // source: shipped, cache or runtime
    Resolved res;
    double build_ms = 0, total_ms = 0;
};
bool select_engine_map(const Engine &e, const std::string &maps_dir, const std::string &cache_dir, const Offsets &expect,
                       const EngineId &id, Selected *out, std::vector<std::string> *log, double budget_ms = 50);

// CFBundleShortVersionString of the "Bitwig Studio.app" that contains path, "" if none.
std::string bitwig_version_near(const std::string &path);

}  // namespace nm
