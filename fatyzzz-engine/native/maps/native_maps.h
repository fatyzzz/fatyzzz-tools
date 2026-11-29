// native-maps: find and patch C++ classes inside Bitwig's audio engine from a declarative, per-build map.
// C++17, no exceptions, no RTTI needed by the library itself, no dependencies.
//
// Two views of the same engine build share every resolver:
//   Engine::live()       the main executable of the current process (inside the injected engine), addresses are
//                        runtime addresses (slid);
//   Engine::file(path)   the engine binary read from disk, chained fixups decoded, addresses are unslid vmaddrs.
// So a resolver or a map check that passes offline on the file passes the same way in the engine.
//
// Thread rules: everything here except log::rt() and the hook functions a mod writes runs at load time on the
// constructor thread or the log thread. Never call resolvers, swap() or log::info() from the audio thread.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace nm {

struct Range {
    uint64_t lo = 0, hi = 0;
    bool has(uint64_t a) const { return a >= lo && a < hi; }
    uint64_t size() const { return hi - lo; }
    explicit operator bool() const { return hi > lo; }
};

// ---------------------------------------------------------------- image

class Image {
public:
    // Engine binary on disk (thin or fat; picks the arm64 slice unless cpu_type is given).
    static std::unique_ptr<Image> open_file(const std::string &path, std::string *err, int cpu_type = 0);
    // The MH_EXECUTE image of this process.
    static std::unique_ptr<Image> main_executable(std::string *err);

    bool live() const { return live_; }
    const std::string &path() const { return path_; }
    uint64_t base() const { return base_; }            // address of the Mach-O header in this view
    int64_t slide() const { return slide_; }           // 0 for files
    uint64_t preferred_base() const { return pref_; }  // unslid __TEXT vmaddr (0x100000000)
    uint64_t rva(uint64_t addr) const { return addr - base_; }
    uint64_t at_rva(uint64_t rva) const { return base_ + rva; }
    const std::string &uuid() const { return uuid_; }  // "6152B2AE-4F73-..." upper case
    int cpu_type() const { return cpu_; }

    Range section(const char *seg, const char *sect) const;
    Range text() const { return section("__TEXT", "__text"); }
    // Pointer to len readable bytes at addr in this view, or nullptr.
    const uint8_t *ptr(uint64_t addr, size_t len) const;
    bool u64(uint64_t addr, uint64_t *out) const;
    bool u32(uint64_t addr, uint32_t *out) const;
    // Size of the function starting exactly at addr (LC_FUNCTION_STARTS), 0 if addr is not a function start.
    uint64_t function_size(uint64_t addr) const;
    // Address of a defined symbol from LC_SYMTAB ("__ZN3flt..." or "_main"), 0 if absent.
    uint64_t symbol(const char *name) const;

    // Writable address of a pointer slot (live only); see swap_pointer().
    bool writable_view() const { return live_; }

    struct Segment {
        std::string name;
        uint64_t addr = 0, size = 0;    // in this view
        uint64_t fileoff = 0, filesize = 0;
        const uint8_t *data = nullptr;  // bytes of addr..addr+size (zero-filled beyond filesize for files)
    };
    struct Section {
        std::string seg, sect;
        Range r;
    };
    const std::vector<Segment> &segments() const { return segs_; }

private:
    Image() = default;
    bool parse(const uint8_t *hdr, size_t avail, std::string *err);
    bool decode_chained_fixups(const uint8_t *cmd, std::string *err);
    const uint8_t *linkedit(uint64_t fileoff, uint64_t size) const;

    bool live_ = false;
    std::string path_, uuid_;
    uint64_t base_ = 0, pref_ = 0;
    int64_t slide_ = 0;
    int cpu_ = 0;
    std::vector<uint8_t> file_;                  // whole file (file mode)
    size_t slice_off_ = 0, slice_size_ = 0;      // the selected Mach-O slice within file_
    std::vector<std::vector<uint8_t>> fixed_;    // decoded copies of segments with chained fixups (file mode)
    std::vector<Segment> segs_;
    std::vector<Section> sects_;
    std::vector<uint64_t> fstarts_;              // sorted function starts in this view
    uint32_t symoff_ = 0, nsyms_ = 0, stroff_ = 0, strsize_ = 0;
};

// In file views, a bound (imported) pointer reads as BIND_TAG | ordinal; it never equals an address in the image.
constexpr uint64_t BIND_TAG = 0xB1D0000000000000ull;

// ---------------------------------------------------------------- byte patterns and signatures

// Pattern grammar (identical in tools/genmap.py): space separated tokens, each one byte:
//   "ef"     exact byte
//   "??"     any byte
//   "40/fc"  value/mask: (byte & 0xfc) == 0x40 (instruction fields, e.g. a register in the low bits)
// arm64 instructions are little endian: "ef 3b b6 6d" is stp d15,d14,[sp,#-0xa0]! (0x6db63bef).
struct Pattern {
    std::vector<uint8_t> val, mask;
    static bool parse(const std::string &text, Pattern *out, std::string *err);
    size_t size() const { return val.size(); }
    bool match(const uint8_t *p) const;
    std::string text;
};

// A function signature. Every present part must hold.
struct Sig {
    bool has_prologue = false;
    Pattern prologue;               // matched at the function start
    std::vector<Pattern> contains;  // found in order, each after the previous match, within the window
    uint64_t within = 0;            // window from the function start; 0 = function size, else 4096 bytes
    uint64_t size = 0;              // exact function size from LC_FUNCTION_STARTS; 0 = not checked
};

// Checks sig against the function at fn. On failure *why (if given) names the first failing part.
bool verify(const Image &img, uint64_t fn, const Sig &sig, std::string *why = nullptr);
// Every address in r where p matches (at most max results).
std::vector<uint64_t> find_all(const Image &img, const Pattern &p, Range r, size_t max = 16);
// arm64: targets of every `bl` in [fn, fn+size) with how many times each is called.
std::vector<std::pair<uint64_t, int>> call_targets(const Image &img, uint64_t fn, uint64_t size);

// ---------------------------------------------------------------- RTTI -> vtable

// Primary vtable of a class found from its Itanium typeinfo name:
// name string (__TEXT,__const) <- typeinfo.name (typeinfo+8) <- vtable[-1] (offset_to_top 0 before it).
class Vtable {
public:
    bool ok() const { return addr_ != 0; }
    const std::string &error() const { return err_; }
    const std::string &rtti() const { return rtti_; }
    uint64_t address() const { return addr_; }  // address point: &vtable[0]
    uint64_t typeinfo() const { return ti_; }
    uint64_t name() const { return name_; }
    int entries() const { return n_; }          // leading entries pointing into __TEXT,__text
    int candidates() const { return cand_; }    // vtables found for this typeinfo (1 expected)
    uint64_t slot(int i) const;                 // function address in slot i (0 if out of range)
    uint64_t slot_address(int i) const { return addr_ + 8ull * (uint64_t)i; }
    bool verify(int slot, const Sig &sig, std::string *why = nullptr) const;
    // Live only: atomically replace slot i with fn, *orig gets the old pointer. Restore with restore(i) or
    // nm::restore_all(). Refuses a slot index >= entries().
    bool swap(int slot, void *fn, void **orig, std::string *why = nullptr) const;
    bool restore(int slot, std::string *why = nullptr) const;
    const Image *image() const { return img_; }

private:
    friend class Engine;
    const Image *img_ = nullptr;
    std::string rtti_, err_;
    uint64_t addr_ = 0, ti_ = 0, name_ = 0;
    int n_ = 0, cand_ = 0;
};

class Engine {
public:
    static Engine live();
    static Engine file(const std::string &path);
    explicit Engine(std::unique_ptr<Image> img, std::string err = {});
    Engine() : Engine(nullptr, "no image") {}

    bool ok() const { return img_ != nullptr; }
    const std::string &error() const { return err_; }
    const Image &image() const { return *img_; }

    Vtable vtable(const char *mangled) const;  // e.g. "N3flt4core22Slice2TimeStrechWorkerE"
    uint64_t typeinfo_name(const char *mangled) const;
    uint64_t typeinfo(uint64_t name_addr) const;

private:
    std::unique_ptr<Image> img_;
    std::string err_;
};

// ---------------------------------------------------------------- patching

// Live only: atomically store value into the pointer at addr (making its page writable for the store and putting
// the old protection back). *old gets the previous value. Records the swap for restore()/restore_all().
bool swap_pointer(uint64_t addr, uint64_t value, uint64_t *old, std::string *why = nullptr);
// Puts the recorded original back if the slot still holds our value.
bool restore_pointer(uint64_t addr, std::string *why = nullptr);
void restore_all();

// All-or-nothing set of vtable swaps for one mod: commit() applies every swap or none.
class Batch {
public:
    void add(const Vtable &vt, int slot, void *fn, void **orig);
    bool commit(std::string *why = nullptr);
    void rollback();
    size_t size() const { return items_.size(); }

private:
    struct Item {
        const Vtable *vt;
        int slot;
        void *fn;
        void **orig;
        bool done;
    };
    std::vector<Item> items_;
};

// ---------------------------------------------------------------- map files

// Minimal JSON value (objects keep key order). Only used at load time.
struct Json {
    enum Type { NUL, BOOL, NUM, STR, ARR, OBJ } type = NUL;
    bool b = false;
    double num = 0;
    std::string str;
    std::vector<Json> arr;
    std::vector<std::pair<std::string, Json>> obj;
    static bool parse(const std::string &text, Json *out, std::string *err);
    const Json *get(const char *key) const;  // object member or nullptr
    bool u64(uint64_t *out) const;          // number, or "0x..."/decimal string
};

// A map is one native mod's needs resolved for one engine build (format "bml-native-map-v1").
struct Map {
    struct Slot {
        int index = 0;
        std::string name;
        bool has_rva = false;
        uint64_t rva = 0;
        Sig sig;
        std::string same_as_class;
        int same_as_slot = -1;
        bool swap = false;  // the mod replaces this slot (the loader refuses two mods swapping one slot)
    };
    struct Class {
        std::string key, rtti;
        bool has_vtable = false;
        uint64_t vtable_rva = 0;
        int entries = -1;
        std::vector<Slot> slots;
    };
    struct Function {
        std::string name, symbol;
        bool has_rva = false;
        uint64_t rva = 0;
        Sig sig;
        std::string called_by_class;  // "Class[slot]" caller
        int called_by_slot = -1;
        int min_calls = 0;
    };
    struct Field {
        std::string name;
        uint64_t offset = 0;
        std::string in_class;  // evidence: patterns found in this class slot's function
        int in_slot = -1;
        std::vector<Pattern> evidence;
    };
    std::string format, mod, engine_key, uuid, sha256, platform, arch, bitwig_version;
    std::vector<Class> classes;
    std::vector<Function> functions;
    std::vector<Field> fields;

    static bool load(const std::string &path, Map *out, std::string *err);
    static bool parse(const std::string &text, Map *out, std::string *err);
};

// Everything a mod needs, resolved and checked against the running (or on-disk) engine.
class Resolved {
public:
    const Vtable *vtable(const std::string &cls) const;
    uint64_t slot(const std::string &cls, int index) const;  // function address, 0 if not declared
    uint64_t function(const std::string &name) const;
    uint64_t field(const std::string &name) const;           // ~0 if not declared
    std::vector<std::pair<std::string, Vtable>> vtables;
    std::vector<std::pair<std::string, uint64_t>> functions, fields;
};

// Checks every entry of the map (identity, vtables, slots, signatures, functions, field evidence). Returns true
// only when nothing failed; problems lists every failure (not just the first) for the log.
bool apply(const Engine &e, const Map &m, Resolved *out, std::vector<std::string> *problems);

// ---------------------------------------------------------------- loader context

// What native-loader-framework told this mod (BML_NATIVE_MANIFEST).
struct ModContext {
    bool found = false;     // listed in the manifest
    bool disabled = false;  // kill switch (manifest flag, BML_NATIVE_DISABLED, or data_dir/native-disabled file)
    std::string id, map_path, data_dir, log_path;
};
ModContext mod_context(const char *mod_id);

// ---------------------------------------------------------------- logging

namespace log {
// Starts the background writer (idempotent). Lines go to path, appended.
void start(const char *path);
// Load-time logging (formats on the calling thread; not for the audio thread).
void info(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
// Audio-thread safe: no allocation, lock, syscall or formatting. fmt must be a string literal; it is formatted by
// the writer thread with the four arguments as long long (use %lld / %llx). Drops the record when the ring is full.
void rt(const char *fmt, long long a = 0, long long b = 0, long long c = 0, long long d = 0);
uint64_t dropped();
// Writes everything queued now (tests, shutdown).
void flush();
}  // namespace log

}  // namespace nm
