// See runtime_map.h. The class/slot/function part mirrors tools/genmap.py gen() for specs/fatyzzz-engine.json, the
// field part replaces the spec's fixed offsets with offsets decoded from the instructions that access them.
#include "runtime_map.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <initializer_list>
#include <map>

#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>

namespace nm {
namespace {

using Clock = std::chrono::steady_clock;

std::string hexs(uint64_t v) {
    char b[24];
    snprintf(b, sizeof b, "0x%llx", (unsigned long long)v);
    return b;
}

// ---------------------------------------------------------------- JSON text, formatted like Python json.dumps(indent=2)

Json jstr(const std::string &s) {
    Json j;
    j.type = Json::STR;
    j.str = s;
    return j;
}
Json jnum(uint64_t v) {
    Json j;
    j.type = Json::NUM;
    j.num = (double)v;
    return j;
}
Json jbool(bool b) {
    Json j;
    j.type = Json::BOOL;
    j.b = b;
    return j;
}
Json jobj() {
    Json j;
    j.type = Json::OBJ;
    return j;
}
Json jarr(const std::vector<std::string> &v) {
    Json j;
    j.type = Json::ARR;
    for (auto &s : v) j.arr.push_back(jstr(s));
    return j;
}
void put(Json &o, const char *k, Json v) { o.obj.push_back({k, std::move(v)}); }

void dump_str(const std::string &s, std::string *o) {
    *o += '"';
    for (unsigned char c : s) {
        if (c == '"' || c == '\\') *o += '\\', *o += (char)c;
        else if (c == '\n') *o += "\\n";
        else if (c < 0x20 || c >= 0x7f) {  // ensure_ascii; our strings are ASCII anyway
            char b[8];
            snprintf(b, sizeof b, "\\u%04x", c);
            *o += b;
        } else *o += (char)c;
    }
    *o += '"';
}

void dump(const Json &j, int ind, std::string *o) {
    std::string pad(ind + 2, ' ');
    switch (j.type) {
    case Json::NUL: *o += "null"; break;
    case Json::BOOL: *o += j.b ? "true" : "false"; break;
    case Json::NUM: *o += std::to_string((long long)j.num); break;
    case Json::STR: dump_str(j.str, o); break;
    case Json::ARR:
        if (j.arr.empty()) { *o += "[]"; break; }
        *o += "[\n";
        for (size_t i = 0; i < j.arr.size(); i++) {
            *o += pad;
            dump(j.arr[i], ind + 2, o);
            *o += i + 1 < j.arr.size() ? ",\n" : "\n";
        }
        *o += std::string(ind, ' ') + "]";
        break;
    case Json::OBJ:
        if (j.obj.empty()) { *o += "{}"; break; }
        *o += "{\n";
        for (size_t i = 0; i < j.obj.size(); i++) {
            *o += pad;
            dump_str(j.obj[i].first, o);
            *o += ": ";
            dump(j.obj[i].second, ind + 2, o);
            *o += i + 1 < j.obj.size() ? ",\n" : "\n";
        }
        *o += std::string(ind, ' ') + "}";
        break;
    }
}

// ---------------------------------------------------------------- patterns (grammar of native_maps.h / genmap.py)

// One arm64 instruction as four pattern tokens: "??" for a free byte, "ab" exact, "ab/fc" value/mask.
std::string insn_pattern(uint32_t v, uint32_t m) {
    std::string s;
    for (int k = 0; k < 4; k++) {
        unsigned b = (v >> 8 * k) & 0xff, mm = (m >> 8 * k) & 0xff;
        char t[8];
        if (mm == 0) snprintf(t, sizeof t, "??");
        else if (mm == 0xff) snprintf(t, sizeof t, "%02x", b);
        else snprintf(t, sizeof t, "%02x/%02x", b & mm, mm);
        if (k) s += ' ';
        s += t;
    }
    return s;
}

// genmap.py insn_mask(): the bits of an instruction that do not depend on where code or data was placed
uint32_t insn_mask(uint32_t i) {
    if ((i & 0x7C000000) == 0x14000000) return 0xFC000000;  // b, bl
    if ((i & 0x1F000000) == 0x10000000) return 0x9F00001F;  // adr, adrp
    if ((i & 0x3B000000) == 0x18000000) return 0xFF00001F;  // ldr (literal)
    if ((i & 0xFF000010) == 0x54000000) return 0xFF00001F;  // b.cond
    if ((i & 0x7E000000) == 0x34000000) return 0xFF00001F;  // cbz, cbnz
    if ((i & 0x7E000000) == 0x36000000) return 0xFFF8001F;  // tbz, tbnz
    return 0xFFFFFFFF;
}

// genmap.py prologue(): the first n bytes of fn as a pattern, placement dependent bits wildcarded
std::string prologue_text(const Image &img, uint64_t fn, uint64_t size, uint64_t n) {
    n = (std::min(n, size ? size : n)) / 4 * 4;
    const uint8_t *b = img.ptr(fn, n);
    if (!b) return "";
    std::string s;
    uint32_t pages = 0;  // registers holding an adrp result
    for (uint64_t i = 0; i < n; i += 4) {
        uint32_t in;
        memcpy(&in, b + i, 4);
        uint32_t mk = insn_mask(in);
        if ((pages >> ((in >> 5) & 31) & 1) && ((in & 0xFF800000) == 0x91000000 || (in & 0x3B000000) == 0x39000000))
            mk = 0xFFC003FF;
        if ((in & 0x9F000000) == 0x90000000) pages |= 1u << (in & 31);
        else if ((in & 0x7C000000) != 0x14000000) pages &= ~(1u << (in & 31));
        if (i) s += ' ';
        s += insn_pattern(in, mk);
    }
    return s;
}

bool pat(const std::string &t, Pattern *p) {
    std::string err;
    return Pattern::parse(t, p, &err);
}

Sig sig_of(const char *prologue, std::initializer_list<const char *> contains) {
    Sig s;
    if (prologue) s.has_prologue = pat(prologue, &s.prologue);
    for (const char *c : contains) {
        Pattern p;
        if (pat(c, &p)) s.contains.push_back(p);
    }
    return s;
}

// ---------------------------------------------------------------- arm64 decoding

uint32_t rd(uint32_t i) { return i & 31; }
uint32_t rn(uint32_t i) { return (i >> 5) & 31; }
bool is_call(uint32_t i) { return (i & 0xFC000000) == 0x94000000 || (i & 0xFFFFFC1F) == 0xD63F0000; }
bool is_branch(uint32_t i) {
    return (i & 0x7C000000) == 0x14000000 || (i & 0xFF000010) == 0x54000000 || (i & 0x7E000000) == 0x34000000 ||
           (i & 0x7E000000) == 0x36000000 || (i & 0xFE1F0000) == 0xD61F0000;  // b/bl, b.cond, cb(n)z, tb(n)z, br/blr/ret
}
// in-function target of a direct branch at index k, -1 if none or outside [0, n)
long branch_target(uint32_t i, long k, long n) {
    long off;
    if ((i & 0x7C000000) == 0x14000000) off = (int32_t)(i << 6) >> 6;
    else if ((i & 0xFF000010) == 0x54000000 || (i & 0x7E000000) == 0x34000000) off = (int32_t)(i << 8) >> 13;
    else if ((i & 0x7E000000) == 0x36000000) off = (int32_t)(i << 13) >> 18;
    else return -1;
    long t = k + off;
    return t >= 0 && t < n ? t : -1;
}

// General purpose registers (bit r = xr, x0..x30) an instruction may write. Over-approximates on purpose: an
// instruction class it does not know counts as writing its Rd, so a "written once" proof can only fail, never lie.
uint32_t gpr_writes(const uint32_t *code, long k) {
    uint32_t i = code[k], w = 0;
    auto add = [&](uint32_t r) { if (r != 31) w |= 1u << r; };
    uint32_t op0 = (i >> 25) & 0xF;
    if (is_call(i)) {
        // ___chkstk_darwin (mov w9,#size; adrp/ldr x16; blr x16) keeps every register but x16/x17
        bool probe = (i & 0xFFFFFC1F) == 0xD63F0000 && rn(i) == 16 && k >= 3 && (code[k - 3] & 0xFFE0001F) == 0x52800009;
        return probe ? (1u << 16 | 1u << 17) : 0x4007FFFFu;  // AAPCS64: x0-x18 and lr
    }
    if ((op0 & 0xE) == 0xA) {  // branches, exceptions, system
        if ((i & 0xFFF00000) == 0xD5300000) add(rd(i));  // mrs
        return w;
    }
    if ((op0 & 0x5) == 0x4) {  // loads and stores
        bool v = (i >> 26) & 1;
        uint32_t cls = (i >> 27) & 7;
        if (cls == 5) {  // pair
            uint32_t idx = (i >> 23) & 3;
            if (((i >> 22) & 1) && !v) add(rd(i)), add((i >> 10) & 31);
            if (idx == 1 || idx == 3) add(rn(i));
            return w;
        }
        if (cls == 7) {  // single register
            bool u = (i >> 24) & 1, b21 = (i >> 21) & 1;
            uint32_t idx = (i >> 10) & 3;
            if (!u && b21 && idx == 0) { add(rd(i)); return w; }  // atomics
            if (((i >> 22) & 3) != 0 && !v) add(rd(i));         // load (prfm counted too)
            if (!u && !b21 && (idx == 1 || idx == 3)) add(rn(i));  // pre/post index writeback
            return w;
        }
        if (cls == 3 && !((i >> 24) & 1)) {  // load literal
            if (!v) add(rd(i));
            return w;
        }
        add(rd(i)), add(rn(i)), add((i >> 16) & 31);  // exclusives, structure loads with writeback, ...
        return w;
    }
    if ((op0 & 0x7) == 0x7) {  // SIMD and FP: only FP<->integer conversions and SIMD copies reach a GPR
        if ((i & 0x5F200000) == 0x1E200000 && ((i >> 10) & 0x3F) == 0) add(rd(i));
        if ((i & 0x9FE08400) == 0x0E000400) add(rd(i));
        return w;
    }
    add(rd(i));  // data processing, immediate or register
    return w;
}

// Facts about one function body used by the field rules.
struct Body {
    uint64_t fn = 0;
    std::vector<uint32_t> code;
    std::vector<uint8_t> target;  // 1 if some direct branch in the body lands here
    std::vector<uint8_t> epi;     // 1 inside an epilogue: from restoring callee-saved registers from sp to ret
    int nwrites[32] = {};
    long first_write[32], only_write[32];  // index of the first / the single write (-1 if none / not exactly one)

    bool load(const Image &img, uint64_t f, uint64_t size) {
        fn = f;
        const uint8_t *b = size >= 4 ? img.ptr(f, size) : nullptr;
        if (!b) return false;
        code.resize(size / 4);
        memcpy(code.data(), b, code.size() * 4);
        long n = (long)code.size();
        target.assign(code.size(), 0);
        epi.assign(code.size(), 0);
        for (int r = 0; r < 32; r++) first_write[r] = only_write[r] = -1;
        // epilogues: ldp/ldr of x19-x30 from [sp] followed by ret within 12 instructions and no other branch
        for (long k = 0; k < n; k++) {
            uint32_t i = code[k];
            bool pair = (i & 0xFFC00000) == 0xA9400000 || (i & 0xFFC00000) == 0xA8C00000;  // ldp x (offset, post)
            bool one = (i & 0xFFC00000) == 0xF9400000;
            if (!(pair || one) || rn(i) != 31 || rd(i) < 19 || rd(i) > 30 || (pair && ((i >> 10) & 31) < 19)) continue;
            for (long j = k + 1; j < n && j <= k + 12; j++) {
                if (code[j] == 0xD65F03C0) {  // ret
                    for (long q = k; q <= j; q++) epi[q] = 1;
                    break;
                }
                if (is_branch(code[j])) break;
            }
        }
        for (long k = 0; k < n; k++) {
            long t = branch_target(code[k], k, n);
            if (t >= 0) target[t] = 1;
            uint32_t w = gpr_writes(code.data(), k);
            if (epi[k]) w &= 0x7FFFF;  // a callee-saved register restored on the way out is not a new value
            for (int r = 0; r < 31; r++)
                if (w >> r & 1) {
                    if (first_write[r] < 0) first_write[r] = k;
                    only_write[r] = ++nwrites[r] == 1 ? k : -1;
                }
        }
        return true;
    }
    long n() const { return (long)code.size(); }
    // register r still holds its entry value (argument) at index k: no write before k on any straight path; we
    // require k before the first write in address order and no branch target at or before k
    bool entry(uint32_t r, long k) const {
        if (first_write[r] >= 0 && first_write[r] < k) return false;
        for (long j = 0; j <= k; j++)
            if (target[j]) return false;
        return true;
    }
    // the value r got at index def reaches k on the only path: def < k, straight line, no other write of r between
    bool straight(uint32_t r, long def, long k) const {
        if (def < 0 || def >= k) return false;
        for (long j = def + 1; j < k; j++)
            if (is_branch(code[j]) || target[j] || (gpr_writes(code.data(), j) >> r & 1)) return false;
        return k >= n() || !target[k];
    }
    // index of the instruction that defines r for a use at k (written once in the body, or straight line), else -1
    long def_for(uint32_t r, long k) const {
        if (only_write[r] >= 0 && only_write[r] < k) return only_write[r];
        for (long j = k - 1; j >= 0; j--)
            if (gpr_writes(code.data(), j) >> r & 1) return straight(r, j, k) ? j : -1;
        return -1;
    }
    // r holds `this` (x0 on entry) at index k
    bool is_this(uint32_t r, long k) const {
        if (r == 0 && entry(0, k)) return true;
        long d = def_for(r, k);
        if (d < 0 || r == 31) return false;
        uint32_t i = code[d];
        return (i & 0xFFE0FFE0) == 0xAA0003E0 && rd(i) == r && is_this((i >> 16) & 31, d);  // mov xr, xs
    }
    // add r, base, #imm, lsl #12 defines r for a use at k: returns imm << 12 and the base, else false
    bool page_add(uint32_t r, long k, uint64_t *v, uint32_t *base, long *def) const {
        long d = def_for(r, k);
        if (d < 0) return false;
        uint32_t i = code[d];
        if ((i & 0xFFC00000) != 0x91400000 || rd(i) != r) return false;  // add xd, xn, #imm, lsl #12 (64-bit)
        *v = (uint64_t)((i >> 10) & 0xFFF) << 12;
        *base = rn(i);
        *def = d;
        return true;
    }
};

// Unsigned-offset loads the evidence patterns use, by access kind: base register, scaled offset.
enum Kind { K_X, K_B, K_S, K_W, K_NONE };
Kind load_kind(uint32_t i, uint64_t *off) {
    uint64_t imm = (i >> 10) & 0xFFF;
    switch (i & 0xFFC00000) {
    case 0xF9400000: *off = imm * 8; return K_X;  // ldr xt, [xn, #imm]
    case 0x39400000: *off = imm; return K_B;      // ldrb wt, [xn, #imm]
    case 0xBD400000: *off = imm * 4; return K_S;  // ldr st, [xn, #imm]
    case 0xB9400000: *off = imm * 4; return K_W;  // ldr wt, [xn, #imm]
    }
    return K_NONE;
}
uint32_t load_insn(Kind k, uint64_t off) {
    switch (k) {
    case K_X: return 0xF9400000 | (uint32_t)(off / 8) << 10;
    case K_B: return 0x39400000 | (uint32_t)off << 10;
    case K_S: return 0xBD400000 | (uint32_t)(off / 4) << 10;
    case K_W: return 0xB9400000 | (uint32_t)(off / 4) << 10;
    default: return 0;
    }
}
bool encodable(Kind k, uint64_t off) {
    uint64_t sc = k == K_X ? 8 : k == K_B ? 1 : 4;
    return off % sc == 0 && off / sc <= 0xFFF;
}

// ---------------------------------------------------------------- the spec (specs/fatyzzz-engine.json), as code

const char *const SLICE = "Slice2TimeStrechWorker", *const INTERP = "InterpolatingTimeStrechWorker";
const char *const SLICE_RTTI = "N3flt4core22Slice2TimeStrechWorkerE";
const char *const INTERP_RTTI = "N3flt4core29InterpolatingTimeStrechWorkerE";
const char *const RENDER_CONTAINS[] = {"09 1a 84 52", "00/e0 10 80 b9", "e0/e0 a3 90 52", "60/e0 3d aa 72"};
const char *const WRITER_PROLOGUE = "00 10 40 fd 01 10 6e 1e 00 20 61 1e 01/1f ?? ?? 54";
const char *const FETCH_PROLOGUE = "ff c3 02 d1 fc 6f 05 a9 fa 67 06 a9 f8 5f 07 a9";
const char *const IN_RENDER = "Slice2TimeStrechWorker[3]", *const IN_RESET = "Slice2TimeStrechWorker[2]";

// State block members in their order within each access kind (beats.h W): the rank rule below.
const char *const X_FIELDS[] = {"clock", "pos_a", "pos_c", "pos_b", "loop_start", "end_a", "next", "start"};
const char *const B_FIELDS[] = {"fast_a", "fast_b", "gate", "b_on", "tail_on", "c_on"};
const char *const S_FIELDS[] = {"gain_a", "gain_b"};
const char *const W_FIELDS[] = {"tail"};
// map order of the fields (spec order)
const char *const FIELD_ORDER[] = {"sample_rate", "source_cache", "state", "clock", "pos_a", "pos_c", "pos_b",
                                   "loop_start", "end_a", "fast_a", "fast_b", "gate", "gain_a", "gain_b", "next",
                                   "start", "tail", "b_on", "tail_on", "c_on", "slice_mode"};

struct Field {
    uint64_t offset = ~0ull;
    std::string note, in;
    std::vector<std::string> evidence;
    bool set = false;
};

struct Ctx {
    std::vector<std::string> *pr;
    Clock::time_point t0;
    double budget;
    bool ok = true;
    void fail(const std::string &s) { ok = false, pr->push_back(s); }
    bool late() {
        double ms = std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
        if (ms <= budget) return false;
        fail("time budget " + std::to_string((int)budget) + " ms exceeded");
        return true;
    }
};

std::string fmt(const char *f, uint64_t a, uint64_t b = 0) {
    char s[160];
    snprintf(s, sizeof s, f, (unsigned long long)a, (unsigned long long)b);
    return s;
}

}  // namespace

// ---------------------------------------------------------------- build

bool build_engine_map(const Engine &e, const EngineId &id, BuildResult *out, std::vector<std::string> *problems,
                      const Offsets *expect, double budget_ms) {
    std::vector<std::string> local;
    Ctx c{problems ? problems : &local, Clock::now(), budget_ms};
    size_t before = c.pr->size();
    BuildResult r;
    if (!e.ok()) { c.fail("engine image: " + e.error()); return false; }
    const Image &img = e.image();
    if (img.cpu_type() != 0x0100000C) { c.fail("not an arm64 image"); return false; }

    // classes: vtables from RTTI, the spec's slot layout and signatures
    Vtable vs = e.vtable(SLICE_RTTI), vi = e.vtable(INTERP_RTTI);
    for (const Vtable *v : {&vs, &vi}) {
        if (!v->ok()) c.fail(v->rtti() + ": " + v->error());
        else if (v->candidates() != 1) c.fail(v->rtti() + ": " + std::to_string(v->candidates()) + " vtables");
    }
    if (!c.ok) return false;
    if (vs.entries() != 5) c.fail(std::string(SLICE) + ": " + std::to_string(vs.entries()) + " entries, spec wants 5");
    if (vi.entries() != 6) c.fail(std::string(INTERP) + ": " + std::to_string(vi.entries()) + " entries, spec wants 6");
    if (!c.ok) return false;
    uint64_t f0 = vs.slot(0), f1 = vs.slot(1), reset = vs.slot(2), render = vs.slot(3), hook = vs.slot(4);
    uint64_t irender = vi.slot(3), ihook = vi.slot(4);
    std::string why;
    if (!verify(img, f0, sig_of(nullptr, {"c0 03 5f d6"}), &why)) c.fail("Slice2TimeStrechWorker[0]: " + why);
    if (hook != ihook) c.fail("Slice2TimeStrechWorker[4]: not the same function as InterpolatingTimeStrechWorker[4]");
    // render: the spec's signature, and engine.cpp's register save prologue (stp d15, d14, [sp, #-0xa0]!)
    Sig rs = sig_of("ef 3b b6 6d", {});
    for (const char *p : RENDER_CONTAINS) rs.contains.push_back(sig_of(nullptr, {p}).contains[0]);
    if (!verify(img, render, rs, &why)) c.fail("render (Slice2TimeStrechWorker[3]): " + why);
    uint64_t rsize = img.function_size(render), zsize = img.function_size(reset);
    if (!rsize || !zsize) c.fail("render/reset are not function starts");
    if (!c.ok || c.late()) return false;

    // functions: unique callees of render with the spec's signatures
    auto calls = call_targets(img, render, rsize);
    uint64_t writer = 0, fetch = 0;
    int nw = 0, nf = 0;
    Sig ws = sig_of(WRITER_PROLOGUE, {}), fs = sig_of(FETCH_PROLOGUE, {});
    for (auto &t : calls) {
        if (verify(img, t.first, ws)) writer = t.first, nw++;
        if (t.second >= 3 && verify(img, t.first, fs)) fetch = t.first, nf++;
    }
    if (nw != 1) c.fail("writer: " + std::to_string(nw) + " candidates");
    if (nf != 1) c.fail("fetch: " + std::to_string(nf) + " candidates");
    if (!c.ok) return false;

    // fields
    Body R, Z;
    if (!R.load(img, render, rsize) || !Z.load(img, reset, zsize)) { c.fail("render/reset not readable"); return false; }
    std::map<std::string, Field> F;
    auto set = [&](const char *name, uint64_t off, std::string note, const char *in, std::vector<std::string> ev) {
        Field &f = F[name];
        f.offset = off, f.note = std::move(note), f.in = in, f.evidence = std::move(ev), f.set = true;
    };

    // worker.state: reset computes this + state with add xd, x0, #imm, lsl #12 (every such add agrees)
    uint64_t state = 0;
    int nstate = 0;
    for (long k = 0; k < Z.n(); k++) {
        uint64_t v;
        uint32_t base;
        long d;
        if (Z.page_add(rd(Z.code[k]), k + 1, &v, &base, &d) && d == k && Z.is_this(base, k)) {
            if (nstate++ && v != state) c.fail("worker.state: reset adds both " + hexs(state) + " and " + hexs(v));
            state = v;
        }
    }
    if (!nstate || !state) { c.fail("worker.state: no add xd, x0, #imm, lsl #12 in reset"); return false; }
    set("state", state, "base of the slice voice state block (beats.h W)", IN_RESET,
        {insn_pattern(0x91400000 | (uint32_t)(state >> 12) << 10, 0xFFFFFFE0)});

    // clock: reset zeroes the voice clock and the three read positions with one stp q, q, [state, #imm]!
    uint64_t clock = 0;
    int nclock = 0;
    for (long k = 0; k < Z.n(); k++) {
        uint32_t i = Z.code[k], base;
        uint64_t v;
        long d;
        if ((i & 0xFFC00000) != 0xAD800000) continue;  // stp qt, qt2, [xn, #imm]! (pre-index, 128-bit)
        if (!Z.page_add(rn(i), k, &v, &base, &d) || v != state || !Z.is_this(base, d)) continue;
        int64_t imm = (int32_t)(i << 10) >> 25;
        clock = state + (uint64_t)(imm * 16), nclock++;
    }
    if (nclock != 1) { c.fail("worker.state.clock: " + std::to_string(nclock) + " stp q pre-index stores to the state in reset"); return false; }

    // render: every load through a register holding this + state, by kind, at or above the clock
    std::vector<uint64_t> by_kind[4];
    int state_regs = 0;
    for (long k = 0; k < R.n(); k++) {
        uint64_t off, v;
        uint32_t base;
        long d;
        Kind kind = load_kind(R.code[k], &off);
        if (kind == K_NONE || R.epi[k] || !R.page_add(rn(R.code[k]), k, &v, &base, &d) || v != state || !R.is_this(base, d)) continue;
        state_regs++;
        uint64_t a = state + off;
        if (a < clock) continue;
        auto &vk = by_kind[kind];
        if (std::find(vk.begin(), vk.end(), a) == vk.end()) vk.push_back(a);
    }
    struct Rank {
        Kind kind;
        const char *const *names;
        size_t n;
        const char *label, *note;
    } ranks[] = {
        {K_X, X_FIELDS, 8, "64-bit", "ldr xT, [state, #%#llx]"},
        {K_B, B_FIELDS, 6, "byte", "byte; ldrb wT, [state, #%#llx]"},
        {K_S, S_FIELDS, 2, "float", "float; ldr sT, [state, #%#llx]"},
        {K_W, W_FIELDS, 1, "int", "int: 0 none, 1 grain, 2 ping-pong; ldr wT, [state, #%#llx]"},
    };
    for (auto &rk : ranks) {
        auto &vk = by_kind[rk.kind];
        std::sort(vk.begin(), vk.end());
        if (vk.size() != rk.n) {
            std::string got;
            for (uint64_t a : vk) got += " " + hexs(a);
            c.fail(std::string("state ") + rk.label + fmt(" loads in render: %llu distinct offsets, spec has %llu:", vk.size(), rk.n) + got);
            continue;
        }
        for (size_t j = 0; j < rk.n; j++) {
            uint64_t m = vk[j] - state;
            if (!encodable(rk.kind, m)) { c.fail(std::string(rk.names[j]) + ": offset not encodable"); continue; }
            set(rk.names[j], vk[j], fmt(rk.note, m), IN_RENDER, {insn_pattern(load_insn(rk.kind, m), 0xFFFFFC00)});
        }
    }
    if (F["clock"].set && F["clock"].offset != clock)
        c.fail("worker.state.clock: render's lowest 64-bit state load " + hexs(F["clock"].offset) + ", reset zeroes from " + hexs(clock));
    // gain_a is also set by reset through mov wN, #lo / movk wN, #hi, lsl #16 = this + gain_a
    if (F["gain_a"].set) {
        uint64_t g = F["gain_a"].offset;
        uint32_t lo = 0x52800000 | (uint32_t)(g & 0xFFFF) << 5, hi = 0x72A00000 | (uint32_t)(g >> 16 & 0xFFFF) << 5;
        int n = 0;
        for (long k = 0; k + 1 < Z.n(); k++)
            if ((Z.code[k] & 0xFFFFFFE0) == lo && (Z.code[k + 1] & 0xFFFFFFE0) == hi && rd(Z.code[k]) == rd(Z.code[k + 1])) n++;
        if (n != 1 || g >> 32) c.fail("worker.state.gain_a: reset does not build " + hexs(g) + " with mov/movk");
        F["gain_a"].note = fmt("float; reset: mov wN,#%#llx / movk wN,#%#llx,lsl#16; render: ldr sT, [state, #", g & 0xFFFF, g >> 16) +
                           hexs(g - state) + "]";
        F["gain_a"].in = IN_RESET;
        F["gain_a"].evidence = {insn_pattern(lo, 0xFFFFFFE0), insn_pattern(hi, 0xFFFFFFE0)};
    }

    // sample_rate: ldrsw xt, [this, #imm] in render (the int the 0x51eb851f division by 100 reads)
    {
        std::vector<uint64_t> v;
        for (long k = 0; k < R.n(); k++)
            if ((R.code[k] & 0xFFC00000) == 0xB9800000 && R.is_this(rn(R.code[k]), k)) {
                uint64_t a = ((R.code[k] >> 10) & 0xFFF) * 4;
                if (std::find(v.begin(), v.end(), a) == v.end()) v.push_back(a);
            }
        if (v.size() != 1) c.fail("worker.sample_rate: " + std::to_string(v.size()) + " ldrsw offsets from this in render");
        else set("sample_rate", v[0], "int32 in Slice2TimeStrechWorker", IN_RENDER,
                 {insn_pattern(0xB9800000 | (uint32_t)(v[0] / 4) << 10, 0xFFFFFFE0)});
    }

    // source_cache: before every bl fetch, x0 = this + imm (add x0, xthis, #imm), the same imm each time
    {
        std::vector<uint64_t> v;
        int nb = 0, bad = 0;
        for (long k = 0; k < R.n(); k++) {
            uint32_t i = R.code[k];
            if ((i & 0xFC000000) != 0x94000000 || R.fn + 4 * k + (int64_t)((int32_t)(i << 6) >> 6) * 4 != fetch) continue;
            nb++;
            long d = R.def_for(0, k);
            uint32_t a = d >= 0 ? R.code[d] : 0;
            if ((a & 0xFFC0001F) != 0x91000000 || !R.is_this(rn(a), d)) { bad++; continue; }  // add x0, xn, #imm
            uint64_t off = (a >> 10) & 0xFFF;
            if (std::find(v.begin(), v.end(), off) == v.end()) v.push_back(off);
        }
        if (nb < 3 || bad || v.size() != 1)
            c.fail(fmt("worker.source_cache: %llu calls to fetch, %llu without add x0, this, #imm", nb, bad) +
                   ", " + std::to_string(v.size()) + " distinct offsets");
        else set("source_cache", v[0], fmt("fetch() cache argument: add x0, xN, #%#llx before each bl fetch", v[0]), IN_RENDER,
                 {insn_pattern(0x91000000 | (uint32_t)v[0] << 10, 0xFFFFFC1F)});
    }

    // source.slice_mode: render reads an int at src + page + lo (add xs, x1, #page, lsl #12; ldr wt, [xs, #lo])
    {
        std::vector<std::pair<uint64_t, uint64_t>> v;
        for (long k = 0; k < R.n(); k++) {
            uint64_t off, page;
            uint32_t base;
            long d;
            if (load_kind(R.code[k], &off) != K_W || R.epi[k] || !R.page_add(rn(R.code[k]), k, &page, &base, &d)) continue;
            if (base != 1 || !R.entry(1, d)) continue;
            if (std::find(v.begin(), v.end(), std::make_pair(page, off)) == v.end()) v.push_back({page, off});
        }
        if (v.size() != 1) c.fail("source.slice_mode: " + std::to_string(v.size()) + " int loads through src + page in render");
        else
            set("slice_mode", v[0].first + v[0].second,
                fmt("int in the render source: add xS, x1, #%#llx, lsl #12 then ldr wT, [xS, #%#llx]", v[0].first >> 12, v[0].second),
                IN_RENDER,
                {insn_pattern(0x91400000 | (uint32_t)(v[0].first >> 12) << 10 | 1u << 5, 0xFFFFFFE0),
                 insn_pattern(load_insn(K_W, v[0].second), 0xFFFFFC00)});
    }
    if (!state_regs) c.fail("render: no load through this + state");
    for (const char *n : FIELD_ORDER)
        if (!F[n].set && c.ok) c.fail(std::string("field ") + n + ": not derived");
    if (!c.ok || c.late()) return false;

    // derived offsets against the ones the caller was compiled for
    auto full = [](const char *n) {
        std::string s = n;
        return s == "sample_rate" || s == "source_cache" || s == "state" ? "worker." + s
               : s == "slice_mode" ? "source." + s : "worker.state." + s;
    };
    for (const char *n : FIELD_ORDER) r.fields.push_back({full(n), F[n].offset});
    if (expect)
        for (auto &kv : *expect) {
            auto it = std::find_if(r.fields.begin(), r.fields.end(), [&](const std::pair<std::string, uint64_t> &f) { return f.first == kv.first; });
            if (it == r.fields.end()) c.fail("field " + kv.first + ": not in the spec");
            else if (it->second != kv.second)
                c.fail("field " + kv.first + ": engine has " + hexs(it->second) + ", code built for " + hexs(kv.second));
        }
    if (!c.ok) return false;

    // the map text, key for key in genmap.py's order
    std::string ver = id.bitwig_version.empty() ? "unknown" : id.bitwig_version;
    std::string bin = img.path().substr(img.path().find_last_of('/') + 1);
    r.key = "macos-" + ver + "-arm64";
    Json m = jobj(), eng = jobj(), classes = jobj(), fns = jobj(), fields = jobj();
    put(m, "format", jstr("bml-native-map-v1"));
    put(m, "mod", jstr("fatyzzz-engine"));
    put(eng, "key", jstr(r.key));
    put(eng, "bitwig_version", jstr(ver));
    put(eng, "platform", jstr("macos"));
    put(eng, "architecture", jstr("arm64"));
    put(eng, "binary", jstr(bin));
    if (!id.sha256.empty()) put(eng, "sha256", jstr(id.sha256));
    put(eng, "uuid", jstr(img.uuid()));
    put(m, "engine", eng);
    auto slot = [&](uint64_t fn, const char *name, uint64_t pbytes, std::vector<std::string> contains, const char *same_as, bool swap) {
        Json s = jobj();
        uint64_t size = img.function_size(fn);
        put(s, "rva", jstr(hexs(img.rva(fn))));
        put(s, "name", jstr(name));
        put(s, "prologue", jstr(prologue_text(img, fn, size, pbytes)));
        put(s, "size", jnum(size));
        if (!contains.empty()) put(s, "contains", jarr(contains));
        if (same_as) put(s, "same_as", jstr(same_as));
        if (swap) put(s, "swap", jbool(true));
        return s;
    };
    Json cs = jobj(), ss = jobj(), ci = jobj(), si = jobj();
    put(cs, "rtti", jstr(SLICE_RTTI));
    put(cs, "vtable", jstr(hexs(img.rva(vs.address()))));
    put(cs, "entries", jnum(5));
    put(ss, "0", slot(f0, "~Slice2TimeStrechWorker (D1)", 32, {"c0 03 5f d6"}, nullptr, false));
    put(ss, "1", slot(f1, "~Slice2TimeStrechWorker (D0)", 4, {}, nullptr, false));
    put(ss, "2", slot(reset, "reset", 32, {}, nullptr, true));
    put(ss, "3", slot(render, "render", 32, {RENDER_CONTAINS[0], RENDER_CONTAINS[1], RENDER_CONTAINS[2], RENDER_CONTAINS[3]}, nullptr, true));
    put(ss, "4", slot(hook, "hook", 32, {}, "InterpolatingTimeStrechWorker[4]", false));
    put(cs, "slots", ss);
    put(ci, "rtti", jstr(INTERP_RTTI));
    put(ci, "vtable", jstr(hexs(img.rva(vi.address()))));
    put(ci, "entries", jnum(6));
    put(si, "3", slot(irender, "render", 32, {}, nullptr, false));
    put(si, "4", slot(ihook, "hook", 32, {}, nullptr, false));
    put(ci, "slots", si);
    put(classes, SLICE, cs);
    put(classes, INTERP, ci);
    put(m, "classes", classes);
    Json w = jobj(), f = jobj();
    put(w, "rva", jstr(hexs(img.rva(writer))));
    put(w, "called_by", jstr(IN_RENDER));
    put(w, "note", jstr("writer(out, n, L, R): interleaves the two 1024-frame stack buffers into the output"));
    put(w, "prologue", jstr(WRITER_PROLOGUE));
    put(w, "size", jnum(img.function_size(writer)));
    put(f, "rva", jstr(hexs(img.rva(fetch))));
    put(f, "called_by", jstr(IN_RENDER));
    put(f, "min_calls", jnum(3));
    put(f, "note", jstr("fetch(this+0x18 cache, src, pos 32.32, channel) -> float"));
    put(f, "prologue", jstr(FETCH_PROLOGUE));
    put(f, "size", jnum(img.function_size(fetch)));
    put(fns, "writer", w);
    put(fns, "fetch", f);
    put(m, "functions", fns);
    for (size_t j = 0; j < r.fields.size(); j++) {
        const Field &fd = F[FIELD_ORDER[j]];
        Json o = jobj(), ev = jobj();
        put(o, "offset", jstr(hexs(fd.offset)));
        put(o, "note", jstr(fd.note));
        put(ev, "in", jstr(fd.in));
        put(ev, "contains", jarr(fd.evidence));
        put(o, "evidence", ev);
        put(fields, r.fields[j].first.c_str(), o);
    }
    put(m, "fields", fields);
    dump(m, 0, &r.json);
    r.json += "\n";
    r.vtable = vs.address(), r.render = render, r.reset = reset, r.fetch = fetch, r.writer = writer;
    r.ms = std::chrono::duration<double, std::milli>(Clock::now() - c.t0).count();
    if (c.late()) return false;
    bool ok = c.pr->size() == before;
    if (ok && out) *out = std::move(r);
    return ok;
}

bool build_and_check(const Engine &e, const EngineId &id, BuildResult *out, Resolved *res,
                     std::vector<std::string> *problems, const Offsets *expect, double budget_ms) {
    std::vector<std::string> local;
    std::vector<std::string> &pr = problems ? *problems : local;
    BuildResult b;
    if (!build_engine_map(e, id, &b, &pr, expect, budget_ms)) return false;
    Map m;
    std::string err;
    if (!Map::parse(b.json, &m, &err)) { pr.push_back("built map does not parse: " + err); return false; }
    Resolved rs;
    if (!apply(e, m, &rs, &pr)) return false;
    // the check resolves functions on its own; it must land where the builder did
    if (rs.function("writer") != b.writer || rs.function("fetch") != b.fetch || rs.slot(SLICE, 3) != b.render ||
        rs.slot(SLICE, 2) != b.reset) {
        pr.push_back("check and builder disagree on render/reset/fetch/writer");
        return false;
    }
    if (out) *out = std::move(b);
    if (res) *res = std::move(rs);
    return true;
}

namespace {
bool fields_match(const Resolved &r, const Offsets &expect, std::string *why) {
    for (auto &kv : expect) {
        uint64_t got = r.field(kv.first);
        if (got != kv.second) {
            *why = "field " + kv.first + ": map has " + (got == ~0ull ? std::string("none") : hexs(got)) + ", code built for " + hexs(kv.second);
            return false;
        }
    }
    return true;
}

bool read_text(const std::string &path, std::string *out) {
    FILE *f = fopen(path.c_str(), "rb");
    if (!f) return false;
    char buf[8192];
    size_t n;
    out->clear();
    while ((n = fread(buf, 1, sizeof buf, f)) > 0 && out->size() < (4u << 20)) out->append(buf, n);
    fclose(f);
    return true;
}

// the map file passes in full on e: parse, identity, apply, expected offsets
bool try_map(const Engine &e, const std::string &path, const Offsets &expect, Resolved *res, std::string *key,
             std::vector<std::string> *log) {
    Map m;
    std::string err, why;
    if (!Map::load(path, &m, &err)) { log->push_back(path + ": " + err); return false; }
    std::vector<std::string> pr;
    Resolved r;
    bool ok = apply(e, m, &r, &pr);
    if (ok && !fields_match(r, expect, &why)) ok = false, pr.push_back(why);
    if (ok && (!r.function("writer") || !r.function("fetch"))) ok = false, pr.push_back("map has no writer/fetch");
    log->push_back(path + ": " + (ok ? "PASS" : "FAIL"));
    for (auto &p : pr) log->push_back("  - " + p);
    if (ok) *res = std::move(r), *key = m.engine_key;
    return ok;
}
}  // namespace

bool select_engine_map(const Engine &e, const std::string &maps_dir, const std::string &cache_dir, const Offsets &expect,
                       const EngineId &id, Selected *out, std::vector<std::string> *log, double budget_ms) {
    auto t0 = Clock::now();
    Selected s;
    std::vector<std::string> local;
    std::vector<std::string> &lg = log ? *log : local;
    if (!e.ok()) { lg.push_back("engine image: " + e.error()); return false; }
    const std::string uuid = e.image().uuid();
    auto done = [&](const char *src) {
        s.source = src;
        s.total_ms = std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
        if (out) *out = std::move(s);
        return true;
    };
    // 1. shipped: only maps naming this build are checked (a map for another build cannot pass anyway)
    if (DIR *d = maps_dir.empty() ? nullptr : opendir(maps_dir.c_str())) {
        std::vector<std::string> names;
        while (dirent *de = readdir(d)) {
            std::string n = de->d_name;
            if (n.size() > 5 && n.compare(n.size() - 5, 5, ".json") == 0) names.push_back(n);
        }
        closedir(d);
        std::sort(names.begin(), names.end());
        for (auto &n : names) {
            std::string text, p = maps_dir + "/" + n;
            Map m;
            std::string err;
            if (!read_text(p, &text) || !Map::parse(text, &m, &err)) continue;
            if (m.platform != "macos" || m.arch != "arm64" || m.uuid != uuid) continue;
            if (try_map(e, p, expect, &s.res, &s.key, &lg)) { s.file = p; return done("shipped"); }
        }
    }
    if (cache_dir.empty()) { lg.push_back("no cache directory"); return false; }
    // 2. cache
    std::string cp = cache_dir + "/" + uuid + ".json";
    struct stat st;
    if (stat(cp.c_str(), &st) == 0 && try_map(e, cp, expect, &s.res, &s.key, &lg)) { s.file = cp; return done("cache"); }
    // 3. runtime
    BuildResult b;
    std::vector<std::string> pr;
    if (!build_and_check(e, id, &b, &s.res, &pr, &expect, budget_ms)) {
        lg.push_back("runtime map: FAIL");
        for (auto &p : pr) lg.push_back("  - " + p);
        return false;
    }
    s.key = b.key, s.build_ms = b.ms, s.file = cp;
    lg.push_back("runtime map " + b.key + ": PASS (built in " + std::to_string(b.ms) + " ms)");
    // cache it for the next launch; a failed write only costs the next launch a rebuild
    for (size_t k = 1; k <= cache_dir.size(); k++)
        if (k == cache_dir.size() || cache_dir[k] == '/') mkdir(cache_dir.substr(0, k).c_str(), 0755);
    std::string tmp = cp + ".tmp" + std::to_string((long)getpid());
    FILE *f = fopen(tmp.c_str(), "wb");
    bool wrote = f && fwrite(b.json.data(), 1, b.json.size(), f) == b.json.size();
    if (f && fclose(f) != 0) wrote = false;
    if (wrote && rename(tmp.c_str(), cp.c_str()) == 0) lg.push_back("cached " + cp);
    else unlink(tmp.c_str()), lg.push_back("could not write " + cp);
    return done("runtime");
}

std::string bitwig_version_near(const std::string &path) {
    size_t k = path.find("Bitwig Studio.app/");
    if (k == std::string::npos) return "";
    std::string plist = path.substr(0, k) + "Bitwig Studio.app/Contents/Info.plist";
    FILE *f = fopen(plist.c_str(), "rb");
    if (!f) return "";
    std::string s;
    char buf[4096];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, f)) > 0 && s.size() < (1u << 20)) s.append(buf, n);
    fclose(f);
    size_t a = s.find("<key>CFBundleShortVersionString</key>");  // XML plist (what Bitwig ships)
    if (a == std::string::npos) return "";
    a = s.find("<string>", a);
    size_t b = a == std::string::npos ? a : s.find("</string>", a);
    if (b == std::string::npos) return "";
    std::string v = s.substr(a + 8, b - a - 8);
    for (char ch : v)
        if (!(isalnum((unsigned char)ch) || ch == '.' || ch == '-')) return "";
    return v;
}

}  // namespace nm
