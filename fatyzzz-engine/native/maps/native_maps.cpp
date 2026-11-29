// native-maps implementation. See native_maps.h.
#include "native_maps.h"

#include <pthread.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#ifdef __APPLE__
#include <mach-o/dyld.h>
#include <mach/mach.h>
#include <mach/mach_time.h>
#else
#include <time.h>
#endif
#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#elif defined(__linux__)
#include <sys/mman.h>
#endif

#if defined(_WIN32)
// MinGW has no memmem.
static void *memmem(const void *h, size_t hn, const void *n, size_t nn) {
    if (!nn) return (void *)h;
    for (const uint8_t *p = (const uint8_t *)h, *e = p + (hn >= nn ? hn - nn + 1 : 0); p < e; p++)
        if (*p == *(const uint8_t *)n && memcmp(p, n, nn) == 0) return (void *)p;
    return nullptr;
}
#endif

namespace nm {

namespace {

constexpr uint32_t MH_MAGIC64 = 0xfeedfacf;
constexpr uint32_t LC_SEG64 = 0x19, LC_SYMTAB_ = 0x2, LC_UUID_ = 0x1b, LC_FSTARTS = 0x26, LC_CHAINED = 0x80000034;
constexpr int CPU_ARM64 = 0x0100000c, CPU_X86_64 = 0x01000007;

template <class T> T rd(const uint8_t *p) {
    T v;
    memcpy(&v, p, sizeof v);
    return v;
}
uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]; }
uint64_t be64(const uint8_t *p) { return (uint64_t)be32(p) << 32 | be32(p + 4); }

void set(std::string *s, const std::string &v) {
    if (s) *s = v;
}

std::string hex(uint64_t v) {
    char b[32];
    snprintf(b, sizeof b, "%#llx", (unsigned long long)v);
    return b;
}

}  // namespace

// ---------------------------------------------------------------- image

std::unique_ptr<Image> Image::open_file(const std::string &path, std::string *err, int cpu_type) {
    std::unique_ptr<Image> img(new Image);
    img->path_ = path;
    FILE *f = fopen(path.c_str(), "rb");
    if (!f) { set(err, "cannot open " + path + ": " + strerror(errno)); return nullptr; }
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    img->file_.resize(n > 0 ? (size_t)n : 0);
    size_t got = n > 0 ? fread(img->file_.data(), 1, (size_t)n, f) : 0;
    fclose(f);
    if (n < 32 || got != (size_t)n) { set(err, "short read: " + path); return nullptr; }
    const uint8_t *d = img->file_.data();
    int want = cpu_type ? cpu_type : CPU_ARM64;
    uint32_t magic = be32(d);
    if (magic == 0xcafebabe || magic == 0xcafebabf) {  // fat (big endian header)
        bool w = magic == 0xcafebabf;
        uint32_t na = be32(d + 4);
        size_t es = w ? 32 : 20;
        for (uint32_t i = 0; i < na && 8 + (i + 1) * es <= (size_t)n; i++) {
            const uint8_t *a = d + 8 + i * es;
            if ((int)be32(a) != want) continue;
            img->slice_off_ = w ? be64(a + 8) : be32(a + 8);
            img->slice_size_ = w ? be64(a + 16) : be32(a + 12);
        }
        if (!img->slice_size_ || img->slice_off_ + img->slice_size_ > (size_t)n) {
            set(err, "no slice for cpu " + hex(want) + " in " + path);
            return nullptr;
        }
    } else {
        img->slice_off_ = 0;
        img->slice_size_ = (size_t)n;
    }
    if (!img->parse(d + img->slice_off_, img->slice_size_, err)) return nullptr;
    if (cpu_type && img->cpu_ != cpu_type) { set(err, "cpu type mismatch"); return nullptr; }
    return img;
}

std::unique_ptr<Image> Image::main_executable(std::string *err) {
#ifdef __APPLE__
    uint32_t n = _dyld_image_count();
    for (uint32_t i = 0; i < n; i++) {
        const mach_header *h = _dyld_get_image_header(i);
        if (!h || h->filetype != 2 /*MH_EXECUTE*/ || h->magic != MH_MAGIC64) continue;
        std::unique_ptr<Image> img(new Image);
        img->live_ = true;
        img->path_ = _dyld_get_image_name(i);
        // load commands follow the header in memory; sizeofcmds bounds them
        size_t avail = 32 + ((const mach_header_64 *)h)->sizeofcmds;
        if (!img->parse((const uint8_t *)h, avail, err)) return nullptr;
        return img;
    }
    set(err, "no 64-bit MH_EXECUTE image");
    return nullptr;
#else
    set(err, "live images are implemented for macOS only (see DESIGN.md, Linux)");
    return nullptr;
#endif
}

const uint8_t *Image::linkedit(uint64_t fileoff, uint64_t size) const {
    if (!live_) {
        if (fileoff + size > slice_size_) return nullptr;
        return file_.data() + slice_off_ + fileoff;
    }
    for (const Segment &s : segs_)
        if (s.name == "__LINKEDIT" && fileoff >= s.fileoff && fileoff + size <= s.fileoff + s.filesize)
            return (const uint8_t *)(uintptr_t)(s.addr + (fileoff - s.fileoff));
    return nullptr;
}

bool Image::parse(const uint8_t *h, size_t avail, std::string *err) {
    if (avail < 32 || rd<uint32_t>(h) != MH_MAGIC64) { set(err, "not a 64-bit Mach-O"); return false; }
    cpu_ = rd<int32_t>(h + 4);
    uint32_t ncmds = rd<uint32_t>(h + 16), sizeofcmds = rd<uint32_t>(h + 20);
    if (32 + (size_t)sizeofcmds > avail) { set(err, "load commands out of range"); return false; }
    const uint8_t *chained = nullptr;
    uint32_t fs_off = 0, fs_size = 0;
    const uint8_t *p = h + 32, *end = p + sizeofcmds;
    for (uint32_t i = 0; i < ncmds; i++) {
        if (p + 8 > end) { set(err, "truncated load command"); return false; }
        uint32_t cmd = rd<uint32_t>(p), sz = rd<uint32_t>(p + 4);
        if (sz < 8 || p + sz > end) { set(err, "bad load command size"); return false; }
        if (cmd == LC_SEG64 && sz >= 72) {
            Segment s;
            s.name.assign((const char *)p + 8, strnlen((const char *)p + 8, 16));
            uint64_t vmaddr = rd<uint64_t>(p + 24);
            s.size = rd<uint64_t>(p + 32);
            s.fileoff = rd<uint64_t>(p + 40);
            s.filesize = rd<uint64_t>(p + 48);
            if (s.name == "__TEXT") pref_ = vmaddr;
            s.addr = vmaddr;  // slid below once the slide is known
            uint32_t nsects = rd<uint32_t>(p + 64);
            for (uint32_t k = 0; k < nsects && 72 + (k + 1) * 80 <= sz; k++) {
                const uint8_t *q = p + 72 + k * 80;
                Section sc;
                sc.sect.assign((const char *)q, strnlen((const char *)q, 16));
                sc.seg.assign((const char *)q + 16, strnlen((const char *)q + 16, 16));
                sc.r.lo = rd<uint64_t>(q + 32);
                sc.r.hi = sc.r.lo + rd<uint64_t>(q + 40);
                sects_.push_back(sc);
            }
            segs_.push_back(s);
        } else if (cmd == LC_UUID_ && sz >= 24) {
            char b[40];
            const uint8_t *u = p + 8;
            snprintf(b, sizeof b, "%02X%02X%02X%02X-%02X%02X-%02X%02X-%02X%02X-%02X%02X%02X%02X%02X%02X", u[0], u[1],
                     u[2], u[3], u[4], u[5], u[6], u[7], u[8], u[9], u[10], u[11], u[12], u[13], u[14], u[15]);
            uuid_ = b;
        } else if (cmd == LC_FSTARTS && sz >= 16) {
            fs_off = rd<uint32_t>(p + 8);
            fs_size = rd<uint32_t>(p + 12);
        } else if (cmd == LC_SYMTAB_ && sz >= 24) {
            symoff_ = rd<uint32_t>(p + 8);
            nsyms_ = rd<uint32_t>(p + 12);
            stroff_ = rd<uint32_t>(p + 16);
            strsize_ = rd<uint32_t>(p + 20);
        } else if (cmd == LC_CHAINED && sz >= 16) {
            chained = p;
        }
        p += sz;
    }
    if (!pref_) { set(err, "no __TEXT segment"); return false; }
    if (live_) slide_ = (int64_t)((uintptr_t)h - pref_);
    base_ = pref_ + slide_;
    for (Segment &s : segs_) {
        s.addr += slide_;
        if (s.name == "__PAGEZERO") continue;
        if (live_) s.data = (const uint8_t *)(uintptr_t)s.addr;
        else if (s.fileoff + s.filesize <= slice_size_) s.data = file_.data() + slice_off_ + s.fileoff;
    }
    for (Section &sc : sects_) sc.r.lo += slide_, sc.r.hi += slide_;
    if (!live_) {
        if (!chained) { set(err, "no LC_DYLD_CHAINED_FIXUPS (legacy rebase opcodes are not supported yet)"); return false; }
        if (!decode_chained_fixups(chained, err)) return false;
    }
    if (fs_size) {
        const uint8_t *q = linkedit(fs_off, fs_size), *qe = q ? q + fs_size : nullptr;
        uint64_t a = pref_ + slide_;
        while (q && q < qe) {
            uint64_t delta = 0;
            int shift = 0;
            uint8_t byte;
            do {
                byte = *q++;
                delta |= (uint64_t)(byte & 0x7f) << shift;
                shift += 7;
            } while ((byte & 0x80) && q < qe);
            if (!delta) break;
            a += delta;
            fstarts_.push_back(a);
        }
    }
    return true;
}

// Rewrites every chained pointer of each data segment (file view) to what dyld would store with slide 0:
// rebases become unslid vmaddrs, binds become BIND_TAG | ordinal.
bool Image::decode_chained_fixups(const uint8_t *cmd, std::string *err) {
    uint32_t doff = rd<uint32_t>(cmd + 8), dsize = rd<uint32_t>(cmd + 12);
    const uint8_t *fx = linkedit(doff, dsize);
    if (!fx || dsize < 28) { set(err, "chained fixups out of range"); return false; }
    uint32_t starts = rd<uint32_t>(fx + 4);
    if (starts + 4 > dsize) { set(err, "bad chained fixups header"); return false; }
    const uint8_t *si = fx + starts;
    uint32_t nseg = rd<uint32_t>(si);
    for (uint32_t i = 0; i < nseg && i < segs_.size(); i++) {
        uint32_t so = rd<uint32_t>(si + 4 + 4 * i);
        if (!so) continue;
        const uint8_t *ss = si + so;
        if (ss + 22 > fx + dsize) { set(err, "bad chained starts"); return false; }
        uint16_t page_size = rd<uint16_t>(ss + 4), fmt = rd<uint16_t>(ss + 6), pages = rd<uint16_t>(ss + 20);
        if (fmt != 2 && fmt != 6) { set(err, "unsupported chained pointer format " + std::to_string(fmt)); return false; }
        Segment &sg = segs_[i];
        fixed_.emplace_back(sg.size, 0);
        std::vector<uint8_t> &buf = fixed_.back();
        if (sg.data) memcpy(buf.data(), sg.data, std::min(sg.filesize, sg.size));
        for (uint16_t pg = 0; pg < pages; pg++) {
            uint16_t start = rd<uint16_t>(ss + 22 + 2 * pg);
            if (start == 0xffff) continue;
            if (start & 0x8000) { set(err, "chain starts with MULTI flag (32-bit format)"); return false; }
            uint64_t off = (uint64_t)pg * page_size + start;
            for (;;) {
                if (off + 8 > buf.size()) { set(err, "chain runs out of segment " + sg.name); return false; }
                uint64_t raw = rd<uint64_t>(&buf[off]), v;
                uint64_t next = (raw >> 51) & 0xfff;
                if (raw >> 63) {
                    v = BIND_TAG | (raw & 0xffffff);
                } else {
                    uint64_t target = raw & 0xfffffffffull, high8 = (raw >> 36) & 0xff;
                    v = (fmt == 6 ? pref_ + target : target) | high8 << 56;
                }
                memcpy(&buf[off], &v, 8);
                if (!next) break;
                off += next * 4;
            }
        }
        sg.data = buf.data();
        sg.filesize = sg.size;  // the copy is the whole vm range
    }
    return true;
}

Range Image::section(const char *seg, const char *sect) const {
    for (const Section &s : sects_)
        if (s.seg == seg && s.sect == sect) return s.r;
    return {};
}

const uint8_t *Image::ptr(uint64_t addr, size_t len) const {
    for (const Segment &s : segs_) {
        if (!s.data) continue;
        uint64_t avail = live_ ? s.size : s.filesize;
        if (addr >= s.addr && addr + len >= addr && addr + len <= s.addr + avail) return s.data + (addr - s.addr);
    }
    return nullptr;
}

bool Image::u64(uint64_t addr, uint64_t *out) const {
    const uint8_t *p = ptr(addr, 8);
    if (p) *out = rd<uint64_t>(p);
    return p != nullptr;
}

bool Image::u32(uint64_t addr, uint32_t *out) const {
    const uint8_t *p = ptr(addr, 4);
    if (p) *out = rd<uint32_t>(p);
    return p != nullptr;
}

uint64_t Image::function_size(uint64_t addr) const {
    auto it = std::lower_bound(fstarts_.begin(), fstarts_.end(), addr);
    if (it == fstarts_.end() || *it != addr) return 0;
    if (it + 1 != fstarts_.end()) return it[1] - addr;
    Range t = text();
    return t.has(addr) ? t.hi - addr : 0;
}

uint64_t Image::symbol(const char *name) const {
    const uint8_t *syms = linkedit(symoff_, (uint64_t)nsyms_ * 16), *strs = linkedit(stroff_, strsize_);
    if (!syms || !strs) return 0;
    size_t len = strlen(name) + 1;
    for (uint32_t i = 0; i < nsyms_; i++) {
        const uint8_t *s = syms + 16 * i;
        uint32_t strx = rd<uint32_t>(s);
        uint8_t type = s[4];
        if ((type & 0xe0) || (type & 0x0e) != 0x0e || strx + len > strsize_) continue;  // stabs / not N_SECT
        if (memcmp(strs + strx, name, len) == 0) return rd<uint64_t>(s + 8) + slide_;
    }
    return 0;
}

// ---------------------------------------------------------------- patterns and signatures

bool Pattern::parse(const std::string &t, Pattern *out, std::string *err) {
    Pattern p;
    p.text = t;
    size_t i = 0;
    auto hexv = [](char c) -> int {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    };
    while (i < t.size()) {
        if (t[i] == ' ' || t[i] == '\t') { i++; continue; }
        size_t j = i;
        while (j < t.size() && t[j] != ' ' && t[j] != '\t') j++;
        std::string tok = t.substr(i, j - i);
        i = j;
        if (tok == "??") { p.val.push_back(0); p.mask.push_back(0); continue; }
        int v0 = tok.size() >= 2 ? hexv(tok[0]) : -1, v1 = tok.size() >= 2 ? hexv(tok[1]) : -1;
        if (v0 < 0 || v1 < 0) { set(err, "bad pattern token '" + tok + "' in '" + t + "'"); return false; }
        uint8_t v = (uint8_t)(v0 << 4 | v1), m = 0xff;
        if (tok.size() == 5 && tok[2] == '/') {
            int m0 = hexv(tok[3]), m1 = hexv(tok[4]);
            if (m0 < 0 || m1 < 0) { set(err, "bad mask in '" + tok + "'"); return false; }
            m = (uint8_t)(m0 << 4 | m1);
        } else if (tok.size() != 2) {
            set(err, "bad pattern token '" + tok + "'");
            return false;
        }
        if (v & ~m) { set(err, "value has bits outside its mask in '" + tok + "'"); return false; }
        p.val.push_back(v);
        p.mask.push_back(m);
    }
    if (p.val.empty()) { set(err, "empty pattern"); return false; }
    *out = std::move(p);
    return true;
}

bool Pattern::match(const uint8_t *p) const {
    for (size_t i = 0; i < val.size(); i++)
        if ((p[i] & mask[i]) != val[i]) return false;
    return true;
}

bool verify(const Image &img, uint64_t fn, const Sig &sig, std::string *why) {
    if (!img.text().has(fn)) { set(why, "function " + hex(fn) + " is not in __text"); return false; }
    uint64_t fsize = img.function_size(fn);
    if (sig.size && fsize != sig.size) {
        set(why, "size " + std::to_string(fsize) + " != expected " + std::to_string(sig.size));
        return false;
    }
    if (sig.has_prologue) {
        const uint8_t *p = img.ptr(fn, sig.prologue.size());
        if (!p || !sig.prologue.match(p)) { set(why, "prologue mismatch: " + sig.prologue.text); return false; }
    }
    if (!sig.contains.empty()) {
        uint64_t win = sig.within ? sig.within : (fsize ? fsize : 4096);
        const uint8_t *p = img.ptr(fn, win);
        if (!p) { set(why, "window of " + std::to_string(win) + " bytes not readable"); return false; }
        uint64_t pos = 0;
        for (const Pattern &c : sig.contains) {
            bool found = false;
            for (; pos + c.size() <= win; pos++)
                if (c.match(p + pos)) { found = true; pos += c.size(); break; }
            if (!found) { set(why, "missing within " + std::to_string(win) + " bytes: " + c.text); return false; }
        }
    }
    return true;
}

std::vector<uint64_t> find_all(const Image &img, const Pattern &pat, Range r, size_t max) {
    std::vector<uint64_t> out;
    const uint8_t *p = r ? img.ptr(r.lo, r.size()) : nullptr;
    if (!p || r.size() < pat.size()) return out;
    size_t n = r.size() - pat.size() + 1;
    for (size_t i = 0; i < n && out.size() < max; i++) {
        if (pat.mask[0] == 0xff) {
            const void *q = memchr(p + i, pat.val[0], n - i);
            if (!q) break;
            i = (size_t)((const uint8_t *)q - p);
        }
        if (pat.match(p + i)) out.push_back(r.lo + i);
    }
    return out;
}

std::vector<std::pair<uint64_t, int>> call_targets(const Image &img, uint64_t fn, uint64_t size) {
    std::vector<std::pair<uint64_t, int>> out;
    const uint8_t *p = img.ptr(fn, size);
    if (!p) return out;
    for (uint64_t i = 0; i + 4 <= size; i += 4) {
        uint32_t in = rd<uint32_t>(p + i);
        if ((in & 0xfc000000) != 0x94000000) continue;  // bl imm26
        uint64_t t = fn + i + (uint64_t)((int64_t)((int32_t)(in << 6) >> 6) * 4);
        auto it = std::find_if(out.begin(), out.end(), [t](const std::pair<uint64_t, int> &e) { return e.first == t; });
        if (it == out.end()) out.push_back({t, 1});
        else it->second++;
    }
    return out;
}

// ---------------------------------------------------------------- RTTI -> vtable

Engine::Engine(std::unique_ptr<Image> img, std::string err) : img_(std::move(img)), err_(std::move(err)) {}

Engine Engine::live() {
    std::string err;
    auto img = Image::main_executable(&err);
    return Engine(std::move(img), err);
}

Engine Engine::file(const std::string &path) {
    std::string err;
    auto img = Image::open_file(path, &err);
    return Engine(std::move(img), err);
}

namespace {
// Data sections that hold typeinfo objects and vtables.
std::vector<Range> data_sections(const Image &img) {
    std::vector<Range> v;
    const char *const S[][2] = {{"__DATA_CONST", "__const"}, {"__DATA", "__const"}, {"__DATA", "__data"}};
    for (auto &s : S)
        if (Range r = img.section(s[0], s[1])) v.push_back(r);
    return v;
}
}  // namespace

uint64_t Engine::typeinfo_name(const char *mangled) const {
    size_t len = strlen(mangled) + 1;  // match the terminating NUL too
    for (const char *sect : {"__const", "__cstring"}) {
        Range r = img_->section("__TEXT", sect);
        const uint8_t *p = r ? img_->ptr(r.lo, r.size()) : nullptr;
        if (!p) continue;
        const uint8_t *q = p, *e = p + r.size();
        while (q < e) {
            const uint8_t *m = (const uint8_t *)memmem(q, (size_t)(e - q), mangled, len);
            if (!m) break;
            if (m == p || m[-1] == 0) return r.lo + (uint64_t)(m - p);
            q = m + 1;
        }
    }
    return 0;
}

uint64_t Engine::typeinfo(uint64_t name) const {
    for (Range r : data_sections(*img_)) {
        const uint8_t *p = img_->ptr(r.lo, r.size());
        if (!p) continue;
        for (uint64_t a = (r.lo + 15) & ~7ull; a + 8 <= r.hi; a += 8)  // starts at lo+8: typeinfo begins 8 earlier
            if (rd<uint64_t>(p + (a - r.lo)) == name) return a - 8;   // typeinfo = {vptr, name, ...}
    }
    return 0;
}

Vtable Engine::vtable(const char *mangled) const {
    Vtable v;
    v.img_ = img_.get();
    v.rtti_ = mangled;
    if (!img_) { v.err_ = "no image: " + err_; return v; }
    Range text = img_->text();
    uint64_t name = typeinfo_name(mangled);
    if (!name) { v.err_ = std::string("typeinfo name not found: ") + mangled; return v; }
    uint64_t ti = typeinfo(name);
    if (!ti) { v.err_ = "no typeinfo points at name " + hex(name); return v; }
    v.name_ = name;
    v.ti_ = ti;
    for (Range r : data_sections(*img_)) {
        const uint8_t *p = img_->ptr(r.lo, r.size());
        if (!p) continue;
        for (uint64_t a = (r.lo + 15) & ~7ull; a + 16 <= r.hi; a += 8) {
            // vtable = {offset_to_top = 0, typeinfo, virtuals...}; a derived typeinfo's base pointer fails the
            // offset/text checks, secondary vtables have offset_to_top != 0
            const uint8_t *q = p + (a - r.lo);
            if (rd<uint64_t>(q) != ti || rd<uint64_t>(q - 8) != 0 || !text.has(rd<uint64_t>(q + 8))) continue;
            if (++v.cand_ > 1) continue;
            v.addr_ = a + 8;
            int n = 0;
            while (a + 16 + 8ull * n <= r.hi && text.has(rd<uint64_t>(q + 8 + 8 * n))) n++;
            v.n_ = n;
        }
    }
    if (!v.addr_) v.err_ = "no vtable for typeinfo " + hex(ti);
    return v;
}

uint64_t Vtable::slot(int i) const {
    uint64_t f = 0;
    if (!img_ || i < 0 || i >= n_ || !img_->u64(slot_address(i), &f)) return 0;
    return f;
}

bool Vtable::verify(int i, const Sig &sig, std::string *why) const {
    uint64_t f = slot(i);
    if (!f) { set(why, "slot " + std::to_string(i) + " out of range (" + std::to_string(n_) + " entries)"); return false; }
    return nm::verify(*img_, f, sig, why);
}

bool Vtable::swap(int i, void *fn, void **orig, std::string *why) const {
    if (!img_ || !img_->live()) { set(why, "swap needs a live image"); return false; }
    if (i < 0 || i >= n_) { set(why, "slot out of range"); return false; }
    // *orig is set before the store: the hook can run on another thread the moment the slot changes
    if (orig) __atomic_store_n(orig, (void *)(uintptr_t)slot(i), __ATOMIC_RELEASE);
    uint64_t old = 0;
    if (!swap_pointer(slot_address(i), (uint64_t)(uintptr_t)fn, &old, why)) return false;
    if (orig) __atomic_store_n(orig, (void *)(uintptr_t)old, __ATOMIC_RELEASE);
    return true;
}

bool Vtable::restore(int i, std::string *why) const {
    if (!img_ || !img_->live()) { set(why, "restore needs a live image"); return false; }
    return restore_pointer(slot_address(i), why);
}

// ---------------------------------------------------------------- patching

namespace {
struct SwapRec {
    uint64_t addr, orig, value;
};
pthread_mutex_t g_swap_mu = PTHREAD_MUTEX_INITIALIZER;
SwapRec g_swaps[256];
int g_nswaps = 0;

bool store_pointer(uint64_t addr, uint64_t value, uint64_t *old, std::string *why) {
    if (addr & 7) { set(why, "unaligned pointer slot"); return false; }
#ifdef __APPLE__
    vm_size_t ps = (vm_size_t)getpagesize();
    vm_address_t page = (vm_address_t)addr & ~(ps - 1);
    vm_address_t ra = page;
    vm_size_t rs = 0;
    vm_region_basic_info_data_64_t info;
    mach_msg_type_number_t cnt = VM_REGION_BASIC_INFO_COUNT_64;
    mach_port_t obj = MACH_PORT_NULL;
    kern_return_t kr =
        vm_region_64(mach_task_self(), &ra, &rs, VM_REGION_BASIC_INFO_64, (vm_region_info_t)&info, &cnt, &obj);
    vm_prot_t prot = (kr == KERN_SUCCESS && ra <= page) ? info.protection : VM_PROT_READ;
    bool flip = !(prot & VM_PROT_WRITE);
    if (flip) {
        kr = vm_protect(mach_task_self(), page, ps, false, VM_PROT_READ | VM_PROT_WRITE);
        if (kr != KERN_SUCCESS)
            kr = vm_protect(mach_task_self(), page, ps, false, VM_PROT_READ | VM_PROT_WRITE | VM_PROT_COPY);
        if (kr != KERN_SUCCESS) { set(why, "vm_protect RW failed: " + std::to_string(kr)); return false; }
    }
    uint64_t *slot = (uint64_t *)(uintptr_t)addr;
    *old = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    __atomic_store_n(slot, value, __ATOMIC_RELEASE);
    if (flip) vm_protect(mach_task_self(), page, ps, false, prot);
    return true;
#elif defined(_WIN32)
    DWORD prot = 0;
    if (!VirtualProtect((void *)(uintptr_t)addr, 8, PAGE_READWRITE, &prot)) {
        set(why, "VirtualProtect RW failed: " + std::to_string(GetLastError()));
        return false;
    }
    uint64_t *slot = (uint64_t *)(uintptr_t)addr;
    *old = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    __atomic_store_n(slot, value, __ATOMIC_RELEASE);
    DWORD tmp;
    VirtualProtect((void *)(uintptr_t)addr, 8, prot, &tmp);
    return true;
#elif defined(__linux__)
    // shortcut: the old protection is not queried (would need /proc/self/maps); vtables live in RELRO, put back R.
    long ps = sysconf(_SC_PAGESIZE);
    void *page = (void *)(uintptr_t)(addr & ~(uint64_t)(ps - 1));
    if (mprotect(page, (size_t)ps, PROT_READ | PROT_WRITE) != 0) {
        set(why, "mprotect RW failed: " + std::to_string(errno));
        return false;
    }
    uint64_t *slot = (uint64_t *)(uintptr_t)addr;
    *old = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    __atomic_store_n(slot, value, __ATOMIC_RELEASE);
    mprotect(page, (size_t)ps, PROT_READ);
    return true;
#else
    (void)value, (void)old;
    set(why, "patching is implemented for macOS only (see DESIGN.md)");
    return false;
#endif
}
}  // namespace

bool swap_pointer(uint64_t addr, uint64_t value, uint64_t *old, std::string *why) {
    pthread_mutex_lock(&g_swap_mu);
    bool ok = false, dup = false;
    for (int i = 0; i < g_nswaps; i++) dup |= g_swaps[i].addr == addr;
    if (dup) set(why, "slot " + hex(addr) + " is already swapped");
    else if (g_nswaps == 256) set(why, "too many swaps");
    else if ((ok = store_pointer(addr, value, old, why))) g_swaps[g_nswaps++] = {addr, *old, value};
    pthread_mutex_unlock(&g_swap_mu);
    return ok;
}

bool restore_pointer(uint64_t addr, std::string *why) {
    pthread_mutex_lock(&g_swap_mu);
    bool ok = false;
    int i = 0;
    while (i < g_nswaps && g_swaps[i].addr != addr) i++;
    if (i == g_nswaps) {
        set(why, "slot " + hex(addr) + " was not swapped");
    } else if (__atomic_load_n((uint64_t *)(uintptr_t)addr, __ATOMIC_ACQUIRE) != g_swaps[i].value) {
        set(why, "slot " + hex(addr) + " changed since our swap; left alone");
        g_swaps[i] = g_swaps[--g_nswaps];  // forget it: restoring now would undo someone else's patch
    } else {
        uint64_t old;
        if ((ok = store_pointer(addr, g_swaps[i].orig, &old, why))) g_swaps[i] = g_swaps[--g_nswaps];
    }
    pthread_mutex_unlock(&g_swap_mu);
    return ok;
}

void restore_all() {
    for (;;) {
        pthread_mutex_lock(&g_swap_mu);
        uint64_t a = g_nswaps ? g_swaps[g_nswaps - 1].addr : 0;
        pthread_mutex_unlock(&g_swap_mu);
        if (!a) return;
        if (!restore_pointer(a)) {  // vm_protect failed: drop the record so the loop ends
            pthread_mutex_lock(&g_swap_mu);
            if (g_nswaps && g_swaps[g_nswaps - 1].addr == a) g_nswaps--;
            pthread_mutex_unlock(&g_swap_mu);
        }
    }
}

void Batch::add(const Vtable &vt, int slot, void *fn, void **orig) { items_.push_back({&vt, slot, fn, orig, false}); }

bool Batch::commit(std::string *why) {
    for (const Item &it : items_) {  // all preconditions first
        if (!it.vt->ok() || !it.vt->image() || !it.vt->image()->live()) { set(why, "vtable not live: " + it.vt->rtti()); return false; }
        if (it.slot < 0 || it.slot >= it.vt->entries()) { set(why, "slot out of range in " + it.vt->rtti()); return false; }
    }
    for (Item &it : items_) {
        std::string w;
        if (!it.vt->swap(it.slot, it.fn, it.orig, &w)) {
            set(why, it.vt->rtti() + "[" + std::to_string(it.slot) + "]: " + w);
            rollback();
            return false;
        }
        it.done = true;
    }
    return true;
}

void Batch::rollback() {
    for (auto it = items_.rbegin(); it != items_.rend(); ++it)
        if (it->done) it->done = !it->vt->restore(it->slot);
}

// ---------------------------------------------------------------- JSON

namespace {
struct JP {
    const std::string &s;
    size_t i = 0;
    std::string err;
    void ws() {
        while (i < s.size() && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++;
    }
    bool fail(const char *m) {
        if (err.empty()) err = std::string(m) + " at offset " + std::to_string(i);
        return false;
    }
    bool str(std::string *out) {
        if (i >= s.size() || s[i] != '"') return fail("expected string");
        i++;
        while (i < s.size() && s[i] != '"') {
            char c = s[i++];
            if (c != '\\') { out->push_back(c); continue; }
            if (i >= s.size()) return fail("bad escape");
            char e = s[i++];
            switch (e) {
            case 'n': out->push_back('\n'); break;
            case 't': out->push_back('\t'); break;
            case 'r': out->push_back('\r'); break;
            case 'b': out->push_back('\b'); break;
            case 'f': out->push_back('\f'); break;
            case 'u': {
                if (i + 4 > s.size()) return fail("bad \\u");
                unsigned cp = (unsigned)strtoul(s.substr(i, 4).c_str(), nullptr, 16);
                i += 4;
                if (cp < 0x80) {
                    out->push_back((char)cp);
                } else if (cp < 0x800) {
                    out->push_back((char)(0xc0 | cp >> 6));
                    out->push_back((char)(0x80 | (cp & 0x3f)));
                } else {
                    out->push_back((char)(0xe0 | cp >> 12));
                    out->push_back((char)(0x80 | ((cp >> 6) & 0x3f)));
                    out->push_back((char)(0x80 | (cp & 0x3f)));
                }
                break;
            }
            default: out->push_back(e);
            }
        }
        if (i >= s.size()) return fail("unterminated string");
        i++;
        return true;
    }
    bool val(Json *v, int depth) {
        if (depth > 64) return fail("too deep");
        ws();
        if (i >= s.size()) return fail("unexpected end");
        char c = s[i];
        if (c == '{') {
            v->type = Json::OBJ;
            i++;
            ws();
            if (i < s.size() && s[i] == '}') { i++; return true; }
            for (;;) {
                ws();
                std::pair<std::string, Json> kv;
                if (!str(&kv.first)) return false;
                ws();
                if (i >= s.size() || s[i++] != ':') return fail("expected ':'");
                if (!val(&kv.second, depth + 1)) return false;
                v->obj.push_back(std::move(kv));
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == '}') { i++; return true; }
                return fail("expected ',' or '}'");
            }
        }
        if (c == '[') {
            v->type = Json::ARR;
            i++;
            ws();
            if (i < s.size() && s[i] == ']') { i++; return true; }
            for (;;) {
                Json e;
                if (!val(&e, depth + 1)) return false;
                v->arr.push_back(std::move(e));
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == ']') { i++; return true; }
                return fail("expected ',' or ']'");
            }
        }
        if (c == '"') { v->type = Json::STR; return str(&v->str); }
        if (s.compare(i, 4, "true") == 0) { v->type = Json::BOOL; v->b = true; i += 4; return true; }
        if (s.compare(i, 5, "false") == 0) { v->type = Json::BOOL; i += 5; return true; }
        if (s.compare(i, 4, "null") == 0) { i += 4; return true; }
        char *end = nullptr;
        v->num = strtod(s.c_str() + i, &end);
        if (end == s.c_str() + i) return fail("bad value");
        v->type = Json::NUM;
        i = (size_t)(end - s.c_str());
        return true;
    }
};
}  // namespace

bool Json::parse(const std::string &text, Json *out, std::string *err) {
    JP p{text, 0, {}};
    *out = Json();
    if (!p.val(out, 0)) { set(err, p.err); return false; }
    p.ws();
    if (p.i != text.size()) { set(err, "trailing data at offset " + std::to_string(p.i)); return false; }
    return true;
}

const Json *Json::get(const char *key) const {
    for (auto &kv : obj)
        if (kv.first == key) return &kv.second;
    return nullptr;
}

bool Json::u64(uint64_t *out) const {
    if (type == NUM && num >= 0) { *out = (uint64_t)num; return true; }
    if (type != STR || str.empty()) return false;
    char *end = nullptr;
    errno = 0;
    unsigned long long v = strtoull(str.c_str(), &end, 0);
    if (errno || *end) return false;
    *out = v;
    return true;
}

// ---------------------------------------------------------------- maps

namespace {
std::string sget(const Json &o, const char *k) {
    const Json *v = o.get(k);
    return v && v->type == Json::STR ? v->str : std::string();
}

// "Class[3]" -> ("Class", 3)
bool parse_ref(const std::string &s, std::string *cls, int *slot) {
    size_t a = s.find('['), b = s.find(']');
    if (a == std::string::npos || b != s.size() - 1 || b <= a + 1) return false;
    *cls = s.substr(0, a);
    *slot = atoi(s.substr(a + 1, b - a - 1).c_str());
    return !cls->empty() && *slot >= 0;
}

bool parse_sig(const Json &o, Sig *sig, std::string *err, const std::string &where) {
    uint64_t v;
    if (const Json *p = o.get("prologue")) {
        if (!Pattern::parse(p->str, &sig->prologue, err)) { *err = where + ": " + *err; return false; }
        sig->has_prologue = true;
    }
    if (const Json *c = o.get("contains")) {
        for (const Json &e : c->arr) {
            Pattern p;
            if (!Pattern::parse(e.str, &p, err)) { *err = where + ": " + *err; return false; }
            sig->contains.push_back(p);
        }
    }
    if (const Json *w = o.get("within"); w && w->u64(&v)) sig->within = v;
    if (const Json *z = o.get("size"); z && z->u64(&v)) sig->size = v;
    return true;
}
}  // namespace

bool Map::load(const std::string &path, Map *out, std::string *err) {
    FILE *f = fopen(path.c_str(), "rb");
    if (!f) { set(err, "cannot open map " + path); return false; }
    std::string text;
    char buf[65536];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, f)) > 0) text.append(buf, n);
    fclose(f);
    return parse(text, out, err);
}

bool Map::parse(const std::string &text, Map *m, std::string *errp) {
    std::string e;
    std::string *err = errp ? errp : &e;
    Json j;
    if (!Json::parse(text, &j, err)) return false;
    if (j.type != Json::OBJ) { *err = "map is not an object"; return false; }
    *m = Map();
    m->format = sget(j, "format");
    if (m->format != "bml-native-map-v1") { *err = "unknown map format '" + m->format + "'"; return false; }
    m->mod = sget(j, "mod");
    if (const Json *en = j.get("engine")) {
        m->engine_key = sget(*en, "key");
        m->uuid = sget(*en, "uuid");
        m->sha256 = sget(*en, "sha256");
        m->platform = sget(*en, "platform");
        m->arch = sget(*en, "architecture");
        m->bitwig_version = sget(*en, "bitwig_version");
    }
    uint64_t v;
    if (const Json *cs = j.get("classes")) {
        for (auto &kv : cs->obj) {
            Class c;
            c.key = kv.first;
            c.rtti = sget(kv.second, "rtti");
            if (c.rtti.empty()) { *err = "class " + c.key + ": no rtti"; return false; }
            if (const Json *x = kv.second.get("vtable"); x && x->u64(&v)) c.has_vtable = true, c.vtable_rva = v;
            if (const Json *x = kv.second.get("entries"); x && x->u64(&v)) c.entries = (int)v;
            if (const Json *ss = kv.second.get("slots")) {
                for (auto &sv : ss->obj) {
                    Slot s;
                    s.index = atoi(sv.first.c_str());
                    s.name = sget(sv.second, "name");
                    if (const Json *x = sv.second.get("swap")) s.swap = x->type == Json::BOOL && x->b;
                    if (const Json *x = sv.second.get("rva"); x && x->u64(&v)) s.has_rva = true, s.rva = v;
                    if (!parse_sig(sv.second, &s.sig, err, c.key + "[" + sv.first + "]")) return false;
                    std::string same = sget(sv.second, "same_as");
                    if (!same.empty() && !parse_ref(same, &s.same_as_class, &s.same_as_slot)) {
                        *err = c.key + ": bad same_as '" + same + "'";
                        return false;
                    }
                    c.slots.push_back(s);
                }
            }
            m->classes.push_back(c);
        }
    }
    if (const Json *fs = j.get("functions")) {
        for (auto &kv : fs->obj) {
            Function f;
            f.name = kv.first;
            f.symbol = sget(kv.second, "symbol");
            if (const Json *x = kv.second.get("rva"); x && x->u64(&v)) f.has_rva = true, f.rva = v;
            if (!parse_sig(kv.second, &f.sig, err, "function " + f.name)) return false;
            std::string cb = sget(kv.second, "called_by");
            if (!cb.empty() && !parse_ref(cb, &f.called_by_class, &f.called_by_slot)) {
                *err = "function " + f.name + ": bad called_by '" + cb + "'";
                return false;
            }
            if (const Json *x = kv.second.get("min_calls"); x && x->u64(&v)) f.min_calls = (int)v;
            m->functions.push_back(f);
        }
    }
    if (const Json *fl = j.get("fields")) {
        for (auto &kv : fl->obj) {
            Field f;
            f.name = kv.first;
            const Json *o = kv.second.get("offset");
            if (!o || !o->u64(&f.offset)) { *err = "field " + f.name + ": no offset"; return false; }
            if (const Json *ev = kv.second.get("evidence")) {
                std::string in = sget(*ev, "in");
                if (!parse_ref(in, &f.in_class, &f.in_slot)) { *err = "field " + f.name + ": bad evidence.in"; return false; }
                if (const Json *c = ev->get("contains"))
                    for (const Json &x : c->arr) {
                        Pattern p;
                        if (!Pattern::parse(x.str, &p, err)) return false;
                        f.evidence.push_back(p);
                    }
            }
            m->fields.push_back(f);
        }
    }
    return true;
}

const Vtable *Resolved::vtable(const std::string &cls) const {
    for (auto &kv : vtables)
        if (kv.first == cls) return &kv.second;
    return nullptr;
}

uint64_t Resolved::slot(const std::string &cls, int index) const {
    const Vtable *v = vtable(cls);
    return v ? v->slot(index) : 0;
}

uint64_t Resolved::function(const std::string &name) const {
    for (auto &kv : functions)
        if (kv.first == name) return kv.second;
    return 0;
}

uint64_t Resolved::field(const std::string &name) const {
    for (auto &kv : fields)
        if (kv.first == name) return kv.second;
    return ~0ull;
}

bool apply(const Engine &e, const Map &m, Resolved *out, std::vector<std::string> *problems) {
    std::vector<std::string> local;
    std::vector<std::string> &pr = problems ? *problems : local;
    size_t before = pr.size();
    Resolved r;
    if (!e.ok()) { pr.push_back("engine image: " + e.error()); return false; }
    const Image &img = e.image();
    int want_cpu = m.arch == "arm64" ? CPU_ARM64 : m.arch == "x86_64" ? CPU_X86_64 : 0;
    if (want_cpu && img.cpu_type() != want_cpu) { pr.push_back("architecture " + m.arch + " does not match the image"); return false; }
    if (!m.uuid.empty() && m.uuid != img.uuid()) {
        pr.push_back("engine build mismatch: map " + m.engine_key + " uuid " + m.uuid + ", image uuid " + img.uuid());
        return false;
    }
    for (const Map::Class &c : m.classes) {
        Vtable vt = e.vtable(c.rtti.c_str());
        if (!vt.ok()) { pr.push_back(c.key + ": " + vt.error()); continue; }
        if (vt.candidates() != 1) pr.push_back(c.key + ": " + std::to_string(vt.candidates()) + " vtables for one typeinfo");
        if (c.has_vtable && img.rva(vt.address()) != c.vtable_rva)
            pr.push_back(c.key + ": vtable at rva " + hex(img.rva(vt.address())) + ", map says " + hex(c.vtable_rva));
        if (c.entries >= 0 && vt.entries() != c.entries)
            pr.push_back(c.key + ": " + std::to_string(vt.entries()) + " entries, map says " + std::to_string(c.entries));
        for (const Map::Slot &s : c.slots) {
            std::string where = c.key + "[" + std::to_string(s.index) + "]", why;
            uint64_t f = vt.slot(s.index);
            if (!f) { pr.push_back(where + ": slot out of range"); continue; }
            if (s.has_rva && img.rva(f) != s.rva) pr.push_back(where + ": rva " + hex(img.rva(f)) + ", map says " + hex(s.rva));
            if (!verify(img, f, s.sig, &why)) pr.push_back(where + ": " + why);
        }
        r.vtables.push_back({c.key, vt});
    }
    for (const Map::Class &c : m.classes)  // same_as needs every class resolved
        for (const Map::Slot &s : c.slots) {
            if (s.same_as_class.empty()) continue;
            uint64_t a = r.slot(c.key, s.index), b = r.slot(s.same_as_class, s.same_as_slot);
            if (!a || !b || a != b)
                pr.push_back(c.key + "[" + std::to_string(s.index) + "]: not the same function as " + s.same_as_class +
                             "[" + std::to_string(s.same_as_slot) + "]");
        }
    for (const Map::Function &f : m.functions) {
        std::string why;
        uint64_t caller = f.called_by_class.empty() ? 0 : r.slot(f.called_by_class, f.called_by_slot);
        if (!f.called_by_class.empty() && !caller) { pr.push_back(f.name + ": caller not resolved"); continue; }
        std::vector<std::pair<uint64_t, int>> calls;
        if (caller) calls = call_targets(img, caller, img.function_size(caller));
        uint64_t a = 0;
        if (f.has_rva) {
            a = img.at_rva(f.rva);
        } else if (!f.symbol.empty()) {
            a = img.symbol(f.symbol.c_str());
        } else {  // unique callee of the caller that matches the signature
            int n = 0;
            for (auto &ct : calls)
                if (ct.second >= f.min_calls && verify(img, ct.first, f.sig)) a = ct.first, n++;
            if (n != 1) { pr.push_back(f.name + ": " + std::to_string(n) + " candidates among the caller's calls"); continue; }
        }
        if (!a) { pr.push_back(f.name + ": not found"); continue; }
        if (!verify(img, a, f.sig, &why)) { pr.push_back(f.name + ": " + why); continue; }
        if (caller) {
            int n = 0, need = std::max(1, f.min_calls);
            for (auto &ct : calls)
                if (ct.first == a) n = ct.second;
            if (n < need) {
                pr.push_back(f.name + ": called " + std::to_string(n) + " times by " + f.called_by_class + "[" +
                             std::to_string(f.called_by_slot) + "], need " + std::to_string(need));
                continue;
            }
        }
        r.functions.push_back({f.name, a});
    }
    for (const Map::Field &f : m.fields) {
        if (!f.in_class.empty()) {
            uint64_t fn = r.slot(f.in_class, f.in_slot);
            Sig s;
            s.contains = f.evidence;
            std::string why;
            if (!fn) { pr.push_back("field " + f.name + ": evidence function not resolved"); continue; }
            if (!verify(img, fn, s, &why)) { pr.push_back("field " + f.name + ": " + why); continue; }
        }
        r.fields.push_back({f.name, f.offset});
    }
    bool ok = pr.size() == before;
    if (out) *out = std::move(r);
    return ok;
}

// ---------------------------------------------------------------- loader context

ModContext mod_context(const char *id) {
    ModContext c;
    c.id = id;
    const char *mp = getenv("BML_NATIVE_MANIFEST");
    if (FILE *f = mp ? fopen(mp, "r") : nullptr) {
        char line[4096];
        while (fgets(line, sizeof line, f)) {
            if (line[0] == '#') continue;
            line[strcspn(line, "\r\n")] = 0;
            std::vector<std::string> col;
            for (char *s = line, *t; s; s = t) {
                t = strchr(s, '\t');
                if (t) *t++ = 0;
                col.push_back(s);
            }
            // mod_id, dylib, map, data_dir, log, enabled
            if (col.size() < 6 || col[0] != id) continue;
            c.found = true;
            c.map_path = col[2];
            c.data_dir = col[3];
            c.log_path = col[4];
            c.disabled = col[5] != "1";
        }
        fclose(f);
    }
    if (const char *d = getenv("BML_NATIVE_DISABLED")) {
        std::string s = std::string(",") + d + ",";
        if (s == ",all," || s.find(std::string(",") + id + ",") != std::string::npos) c.disabled = true;
    }
    struct stat st;
    if (!c.data_dir.empty() && stat((c.data_dir + "/native-disabled").c_str(), &st) == 0) c.disabled = true;
    return c;
}

// ---------------------------------------------------------------- logging

namespace log {
namespace {
struct Entry {
    std::atomic<uint32_t> seq;
    const char *fmt;  // rt: literal to format; info: nullptr (text holds the line)
    long long a[4];
    uint64_t t;
    char text[200];
};
constexpr uint32_t N = 2048;
Entry g_ring[N];
std::atomic<uint32_t> g_head{0}, g_tail{0};
std::atomic<uint64_t> g_dropped{0};
std::atomic<bool> g_started{false};
pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;  // consumers only; producers never lock
char g_path[1024];

uint64_t now() {
#ifdef __APPLE__
    return mach_absolute_time();  // commpage read, no syscall
#else
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);  // vDSO
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
#endif
}

uint64_t g_t0;  // first drained record (consumer side only)

double to_ms(uint64_t t) {
    if (!g_t0) g_t0 = t;
#ifdef __APPLE__
    static mach_timebase_info_data_t tb;
    if (!tb.denom) mach_timebase_info(&tb);
    return (double)(t - g_t0) * tb.numer / tb.denom / 1e6;
#else
    return (double)(t - g_t0) / 1e6;
#endif
}

// Bounded MPMC ring (Vyukov). The stored seq is (sequence - slot index), so the zero-initialised ring is ready
// before any static initialiser runs (a mod's constructor may log first).
uint32_t seq(const Entry &s) { return s.seq.load(std::memory_order_acquire) + (uint32_t)(&s - g_ring); }
void set_seq(Entry &s, uint32_t v) { s.seq.store(v - (uint32_t)(&s - g_ring), std::memory_order_release); }

// A claimed slot's sequence equals its position until publish() makes it pos + 1.
Entry *claim() {
    uint32_t pos = g_head.load(std::memory_order_relaxed);
    for (;;) {
        Entry &s = g_ring[pos % N];
        int32_t d = (int32_t)(seq(s) - pos);
        if (d == 0) {
            if (g_head.compare_exchange_weak(pos, pos + 1, std::memory_order_relaxed)) return &s;
        } else if (d < 0) {
            g_dropped.fetch_add(1, std::memory_order_relaxed);  // full: drop, never wait
            return nullptr;
        } else {
            pos = g_head.load(std::memory_order_relaxed);
        }
    }
}

void publish(Entry *e) { set_seq(*e, seq(*e) + 1); }

void drain() {
    pthread_mutex_lock(&g_mu);
    FILE *f = g_path[0] ? fopen(g_path, "a") : nullptr;
    for (;;) {
        uint32_t pos = g_tail.load(std::memory_order_relaxed);
        Entry &s = g_ring[pos % N];
        if ((int32_t)(seq(s) - (pos + 1)) < 0) break;
        char line[512];
        if (s.fmt) {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wformat-nonliteral"
            snprintf(line, sizeof line, s.fmt, s.a[0], s.a[1], s.a[2], s.a[3]);
#pragma clang diagnostic pop
        } else {
            snprintf(line, sizeof line, "%s", s.text);
        }
        if (f) fprintf(f, "[%d +%.3fms] %s\n", (int)getpid(), to_ms(s.t), line);
        set_seq(s, pos + N);
        g_tail.store(pos + 1, std::memory_order_relaxed);
    }
    if (f) fclose(f);
    pthread_mutex_unlock(&g_mu);
}

void *writer(void *) {
    for (;;) {
        usleep(100 * 1000);
        drain();
    }
    return nullptr;
}
}  // namespace

void start(const char *path) {
    pthread_mutex_lock(&g_mu);
    snprintf(g_path, sizeof g_path, "%s", path);
    pthread_mutex_unlock(&g_mu);
    bool f = false;
    if (!g_started.compare_exchange_strong(f, true)) return;
    pthread_t t;
    if (pthread_create(&t, nullptr, writer, nullptr) == 0) pthread_detach(t);
    else g_started.store(false);
}

void info(const char *fmt, ...) {
    Entry *e = claim();
    if (!e) return;
    e->fmt = nullptr;
    e->t = now();
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(e->text, sizeof e->text, fmt, ap);
    va_end(ap);
    publish(e);
}

void rt(const char *fmt, long long a, long long b, long long c, long long d) {
    Entry *e = claim();
    if (!e) return;
    e->fmt = fmt;
    e->a[0] = a, e->a[1] = b, e->a[2] = c, e->a[3] = d;
    e->t = now();
    publish(e);
}

uint64_t dropped() { return g_dropped.load(std::memory_order_relaxed); }

void flush() { drain(); }
}  // namespace log

}  // namespace nm
