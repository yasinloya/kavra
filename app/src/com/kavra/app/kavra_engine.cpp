#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdio>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <unistd.h>
#include <limits.h>
#include <vector>
#include <chrono>
#include <algorithm>
#include <condition_variable>
#include <deque>
#include <thread>

#include "llama.h"

// Present in the NDK headers only on newer API levels; the kernel on the
// target device (5.15) supports it.  Ignored if the call returns EINVAL.
#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

#define LOG_TAG "KavraEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// ---------------------------------------------------------------------------
// Layer-by-layer pager
//
// The GGUF file is mapped a second time (read-only, private).  llama.cpp keeps
// its own mapping of the same file, so the page cache is shared: madvise() on
// this mapping prefetches / evicts the pages llama.cpp reads.  A hook inside
// ggml-cpu calls kavra_layer_touch() before the first matmul of every block.
// ---------------------------------------------------------------------------

struct LayerStream {
    struct MapRange {
        uintptr_t addr;
        size_t file_off;
        size_t len;
    };

    int fd = -1;
    void * base = nullptr;
    size_t size = 0;
    long page = 4096;
    std::vector<MapRange> maps;                     // llama.cpp + our mmap
    std::vector<std::pair<size_t, size_t>> layers; // file offsets
    std::atomic<int> current{-1};
    std::atomic<bool> active{false};

    std::thread worker;
    std::mutex mu;
    std::condition_variable cv;
    std::deque<int> queue;
    bool quit = false;

    // llama.cpp maps the GGUF itself (MAP_SHARED).  madvise() on our second
    // mapping does not remove those PTEs, so the pages would stay resident.
    // /proc/self/maps gives us the real mapping address and file offset.
    void load_maps(const char * path) {
        maps.clear();
        struct stat st {};
        if (fstat(fd, &st) != 0) return;
        FILE * f = fopen("/proc/self/maps", "r");
        if (!f) return;
        char line[4096];
        const unsigned dev_major = (unsigned) major(st.st_dev);
        const unsigned dev_minor = (unsigned) minor(st.st_dev);
        while (fgets(line, sizeof(line), f)) {
            unsigned long long a = 0, b = 0, off = 0, ino = 0;
            unsigned dmaj = 0, dmin = 0;
            char perms[8] = {0};
            int n = sscanf(line, "%llx-%llx %7s %llx %x:%x %llu",
                           &a, &b, perms, &off, &dmaj, &dmin, &ino);
            if (n < 7 || b <= a) continue;
            if (ino != (unsigned long long) st.st_ino) continue;
            if (dmaj != dev_major || dmin != dev_minor) continue;
            maps.push_back({(uintptr_t) a, (size_t) off, (size_t) (b - a)});
        }
        fclose(f);
        LOGI("layer stream: %d file mappings (inode %llu)", (int) maps.size(),
             (unsigned long long) st.st_ino);
    }

    void advise(size_t off, size_t len, int advice) {
        if (len == 0) return;
        size_t start = off & ~(size_t) (page - 1);
        size_t end = (off + len + page - 1) & ~(size_t) (page - 1);
        if (start >= size) return;
        if (end > size) end = size;
        if (end <= start) return;

        if (!maps.empty()) {
            for (const auto & m : maps) {
                size_t m_end = m.file_off + m.len;
                size_t s = std::max(start, m.file_off);
                size_t e = std::min(end, m_end);
                if (e <= s) continue;
                void * p = (void *) (m.addr + (s - m.file_off));
                if (advice == MADV_DONTNEED) {
                    // Unmap the PTEs of llama.cpp's mapping first, otherwise
                    // the kernel cannot drop the page-cache pages.
                    madvise(p, e - s, MADV_DONTNEED);
#ifdef MADV_PAGEOUT
                    madvise(p, e - s, MADV_PAGEOUT);
#endif
                } else {
                    madvise(p, e - s, advice);
                }
            }
        } else if (base) {
            // Fallback: no /proc/self/maps entry found.
            madvise((char *) base + start, end - start, advice);
        }

        if ((advice == MADV_DONTNEED) && fd >= 0) {
            posix_fadvise(fd, (off_t) start, (off_t) (end - start),
                          POSIX_FADV_DONTNEED);
        }
    }

    void loop() {
        for (;;) {
            int il = -1;
            {
                std::unique_lock<std::mutex> lk(mu);
                cv.wait(lk, [&] { return quit || !queue.empty(); });
                if (quit && queue.empty()) return;
                il = queue.front();
                queue.pop_front();
            }
            if (il >= 0 && il < (int) layers.size()) {
                advise(layers[il].first, layers[il].second - layers[il].first,
                       MADV_WILLNEED);
            }
        }
    }

    void prefetch(int il) {
        if (!active || il < 0 || il >= (int) layers.size()) return;
        {
            std::lock_guard<std::mutex> lk(mu);
            if (queue.size() > 8) return;
            queue.push_back(il);
        }
        cv.notify_one();
    }

    void start(const char * path) {
        parse(path);
        if (layers.empty()) return;
        load_maps(path);
        worker = std::thread([this] { loop(); });
        active = true;
        for (int i = 0; i < 3 && i < (int) layers.size(); i++) prefetch(i);
        LOGI("layer stream: %d layers, file %zu MB", (int) layers.size(),
             size / (1024 * 1024));
    }

    void stop() {
        active = false;
        {
            std::lock_guard<std::mutex> lk(mu);
            quit = true;
        }
        cv.notify_all();
        if (worker.joinable()) worker.join();
        if (base) munmap(base, size);
        base = nullptr;
        if (fd >= 0) close(fd);
        fd = -1;
        layers.clear();
        maps.clear();
        current = -1;
    }

    // ---- minimal GGUF tensor-table parser (header only) ----
    bool pread_all(void * dst, size_t n, size_t off) {
        char * p = (char *) dst;
        while (n > 0) {
            ssize_t r = pread(fd, p, n, (off_t) off);
            if (r <= 0) return false;
            p += r;
            n -= (size_t) r;
            off += (size_t) r;
        }
        return true;
    }

    bool read_u32(uint32_t & v, size_t & off) {
        if (!pread_all(&v, 4, off)) return false;
        off += 4;
        return true;
    }
    bool read_u64(uint64_t & v, size_t & off) {
        if (!pread_all(&v, 8, off)) return false;
        off += 8;
        return true;
    }
    bool read_str(std::string & s, size_t & off, size_t max = 4096) {
        uint64_t n = 0;
        if (!read_u64(n, off)) return false;
        if (n > max) return false;
        s.resize((size_t) n);
        if (n && !pread_all(&s[0], (size_t) n, off)) return false;
        off += (size_t) n;
        return true;
    }
    bool skip(uint64_t n, size_t & off) {
        if (n > (uint64_t) size) return false;
        off += (size_t) n;
        return off <= size;
    }
    // type sizes for scalar values (little endian)
    static size_t scalar_size(uint32_t t) {
        switch (t) {
            case 0: case 1: case 7: return 1; // u8/i8/bool
            case 2: case 3: return 2;
            case 4: case 5: case 6: return 4;
            case 10: case 11: case 12: return 8;
            default: return 0;
        }
    }
    bool skip_value(uint32_t t, size_t & off) {
        if (t == 8) {
            std::string tmp;
            return read_str(tmp, off, 1u << 20);
        }
        if (t == 9) {
            uint32_t et = 0;
            uint64_t cnt = 0;
            if (!read_u32(et, off) || !read_u64(cnt, off)) return false;
            if (cnt > 100000000ull) return false;
            for (uint64_t i = 0; i < cnt; i++) {
                if (!skip_value(et, off)) return false;
            }
            return true;
        }
        size_t s = scalar_size(t);
        return s > 0 && skip(s, off);
    }

    static int layer_of(const std::string & name) {
        if (name.rfind("blk.", 0) != 0) return -1;
        int v = 0;
        size_t i = 4;
        bool any = false;
        while (i < name.size() && name[i] >= '0' && name[i] <= '9') {
            v = v * 10 + (name[i] - '0');
            any = true;
            i++;
            if (v > 1000) return -1;
        }
        if (!any) return -1;
        if (i < name.size() && name[i] != '.') return -1;
        return v;
    }

    void parse(const char * path) {
        fd = open(path, O_RDONLY);
        if (fd < 0) return;
        struct stat st {};
        if (fstat(fd, &st) != 0 || st.st_size < 64) { close(fd); fd = -1; return; }
        size = (size_t) st.st_size;
        page = sysconf(_SC_PAGESIZE);

        size_t off = 0;
        uint32_t magic = 0, version = 0;
        uint64_t n_tensors = 0, n_kv = 0;
        if (!read_u32(magic, off) || magic != 0x46554747) { // "GGUF"
            close(fd); fd = -1; return;
        }
        if (!read_u32(version, off) || version < 2 || version > 3) {
            close(fd); fd = -1; return;
        }
        if (!read_u64(n_tensors, off) || !read_u64(n_kv, off)) {
            close(fd); fd = -1; return;
        }
        if (n_tensors == 0 || n_tensors > 100000 || n_kv > 100000) {
            close(fd); fd = -1; return;
        }

        uint64_t alignment = 32;
        uint64_t split_count = 1;
        for (uint64_t i = 0; i < n_kv; i++) {
            std::string key;
            if (!read_str(key, off, 4096)) break;
            uint32_t t = 0;
            if (!read_u32(t, off)) break;
            if (key == "general.alignment" && t == 4) {
                uint32_t v = 0;
                if (!read_u32(v, off)) break;
                if (v >= 8 && v <= 4096) alignment = v;
                continue;
            }
            if (key == "split.count" && (t == 2 || t == 4)) {
                uint32_t v = 0;
                if (t == 2) {
                    uint16_t x = 0;
                    if (!pread_all(&x, 2, off)) break;
                    off += 2;
                    v = x;
                } else if (!read_u32(v, off)) {
                    break;
                }
                split_count = v;
                continue;
            }
            if (!skip_value(t, off)) break;
        }

        // Split models: the tensor offsets are per-file and the first shard
        // does not contain every block.  Streaming is disabled for them.
        if (split_count > 1) {
            LOGI("layer stream: split model (%llu shards), disabled",
                 (unsigned long long) split_count);
            close(fd); fd = -1; return;
        }

        struct TensorInfo {
            int layer;
            uint64_t off;
        };
        std::vector<TensorInfo> tensors;
        tensors.reserve((size_t) n_tensors);
        for (uint64_t i = 0; i < n_tensors; i++) {
            std::string name;
            if (!read_str(name, off, 512)) break;
            uint32_t n_dims = 0;
            if (!read_u32(n_dims, off)) break;
            if (n_dims > 8) break;
            for (uint32_t d = 0; d < n_dims; d++) {
                uint64_t dim = 0;
                if (!read_u64(dim, off)) break;
            }
            uint32_t type = 0;
            uint64_t data_off = 0;
            if (!read_u32(type, off)) break;
            if (!read_u64(data_off, off)) break;
            int il = layer_of(name);
            if (il >= 0) tensors.push_back({il, data_off});
        }
        if (tensors.empty()) { close(fd); fd = -1; return; }

        size_t data_start = (off + alignment - 1) / alignment * alignment;
        std::sort(tensors.begin(), tensors.end(),
                  [](const TensorInfo & a, const TensorInfo & b) { return a.off < b.off; });

        int max_layer = 0;
        for (auto & t : tensors) max_layer = std::max(max_layer, t.layer);
        layers.assign((size_t) max_layer + 1, {SIZE_MAX, 0});

        for (size_t i = 0; i < tensors.size(); i++) {
            uint64_t start = data_start + tensors[i].off;
            uint64_t end = (i + 1 < tensors.size())
                               ? data_start + tensors[i + 1].off
                               : (uint64_t) size;
            if (start >= size) continue;
            if (end > size) end = size;
            if (end <= start) continue;
            auto & r = layers[(size_t) tensors[i].layer];
            r.first = std::min(r.first, (size_t) start);
            r.second = std::max(r.second, (size_t) end);
        }
        // Drop empty / malformed layers.
        for (auto & r : layers) {
            if (r.first == SIZE_MAX) r.first = r.second = 0;
        }

        base = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (base == MAP_FAILED) {
            base = nullptr;
            close(fd);
            fd = -1;
            layers.clear();
            return;
        }
        madvise(base, size, MADV_RANDOM);
    }
};

LayerStream * g_stream = nullptr;
std::mutex g_stream_mu;

// called from ggml-cpu on the first matmul of every block
void kavra_layer_touch_impl(const char * name) {
    if (!g_stream || !g_stream->active || !name) return;
    int il = LayerStream::layer_of(name);
    if (il < 0) return;
    int prev = g_stream->current.exchange(il);
    if (prev == il) return;
    // Prefetch the next two blocks while this one is being computed.
    g_stream->prefetch(il + 1);
    g_stream->prefetch(il + 2);
    // Drop blocks that are already finished.  Keep 0 and 1 resident.
    for (int k = 2; k <= 3; k++) {
        int old = il - k;
        if (old >= 2) {
            g_stream->advise(g_stream->layers[(size_t) old].first,
                             g_stream->layers[(size_t) old].second -
                                 g_stream->layers[(size_t) old].first,
                             MADV_DONTNEED);
        }
    }
}

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::mutex mu;
    std::atomic<bool> stop{false};
    std::atomic<bool> busy{false};
    std::vector<llama_token> cache; // tokens currently in the KV cache (seq 0)
    bool low_ram = false;
};

std::once_flag g_backend_once;

void ensure_backend() {
    std::call_once(g_backend_once, [] { llama_backend_init(); });
}

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return "";
    // Convert UTF-16 -> UTF-8 manually so emoji and all BMP chars survive.
    jsize n = env->GetStringLength(s);
    const jchar * u = env->GetStringChars(s, nullptr);
    std::string out;
    out.reserve((size_t) n * 3);
    for (jsize i = 0; i < n; i++) {
        uint32_t c = u[i];
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < n) {
            uint32_t d = u[i + 1];
            if (d >= 0xDC00 && d <= 0xDFFF) {
                c = 0x10000 + ((c - 0xD800) << 10) + (d - 0xDC00);
                i++;
            }
        }
        if (c < 0x80) {
            out.push_back((char) c);
        } else if (c < 0x800) {
            out.push_back((char) (0xC0 | (c >> 6)));
            out.push_back((char) (0x80 | (c & 0x3F)));
        } else if (c < 0x10000) {
            out.push_back((char) (0xE0 | (c >> 12)));
            out.push_back((char) (0x80 | ((c >> 6) & 0x3F)));
            out.push_back((char) (0x80 | (c & 0x3F)));
        } else {
            out.push_back((char) (0xF0 | (c >> 18)));
            out.push_back((char) (0x80 | ((c >> 12) & 0x3F)));
            out.push_back((char) (0x80 | ((c >> 6) & 0x3F)));
            out.push_back((char) (0x80 | (c & 0x3F)));
        }
    }
    env->ReleaseStringChars(s, u);
    return out;
}

void call_void(JNIEnv * env, jobject cb, const char * name, const char * sig, jstring arg) {
    jclass cls = env->GetObjectClass(cb);
    jmethodID m = env->GetMethodID(cls, name, sig);
    if (m) env->CallVoidMethod(cb, m, arg);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void call_void_bytes(JNIEnv * env, jobject cb, const char * name, jbyteArray arg) {
    jclass cls = env->GetObjectClass(cb);
    jmethodID m = env->GetMethodID(cls, name, "([B)V");
    if (m) env->CallVoidMethod(cb, m, arg);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void emit_token(JNIEnv * env, jobject cb, const std::string & text) {
    jbyteArray arr = env->NewByteArray((jsize) text.size());
    env->SetByteArrayRegion(arr, 0, (jsize) text.size(),
                            reinterpret_cast<const jbyte *>(text.data()));
    call_void_bytes(env, cb, "onTokenBytes", arr);
    env->DeleteLocalRef(arr);
}

// Returns the length of the longest prefix that ends on a UTF-8 boundary.
size_t utf8_complete_prefix(const std::string & s) {
    size_t n = s.size();
    size_t i = n;
    // Walk back at most 3 bytes to find the lead byte of the trailing sequence.
    size_t back = 0;
    while (i > 0 && back < 4) {
        --i;
        unsigned char c = (unsigned char) s[i];
        if ((c & 0xC0) == 0x80) { back++; continue; } // continuation byte
        int need = 1;
        if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        size_t have = n - i;
        return have >= (size_t) need ? n : i;
    }
    return n;
}

void emit_finished(JNIEnv * env, jobject cb, const std::string & stats) {
    jstring js = env->NewStringUTF(stats.c_str());
    call_void(env, cb, "onFinished", "(Ljava/lang/String;)V", js);
    env->DeleteLocalRef(js);
}

void emit_error(JNIEnv * env, jobject cb, const std::string & msg) {
    jstring js = env->NewStringUTF(msg.c_str());
    call_void(env, cb, "onError", "(Ljava/lang/String;)V", js);
    env->DeleteLocalRef(js);
}

Engine * eng(jlong h) { return reinterpret_cast<Engine *>(h); }

std::string mem_stats() {
    unsigned long rss = 0, hwm = 0, pss = 0;
    FILE * f = fopen("/proc/self/status", "r");
    if (f) {
        char line[256];
        while (fgets(line, sizeof(line), f)) {
            if (strncmp(line, "VmRSS:", 6) == 0) sscanf(line + 6, "%lu", &rss);
            else if (strncmp(line, "VmHWM:", 6) == 0) sscanf(line + 6, "%lu", &hwm);
        }
        fclose(f);
    }
    f = fopen("/proc/self/smaps_rollup", "r");
    if (f) {
        char line[256];
        while (fgets(line, sizeof(line), f)) {
            if (strncmp(line, "Pss:", 4) == 0) { sscanf(line + 4, "%lu", &pss); break; }
        }
        fclose(f);
    }
    char buf[160];
    snprintf(buf, sizeof(buf), "RSS %lu MB · PSS %lu MB · tepe %lu MB",
             rss / 1024, pss / 1024, hwm / 1024);
    return buf;
}

} // namespace

// Exported with C linkage so the patched ggml-cpu static library can call it.
extern "C" void kavra_layer_touch(const char * name) {
    kavra_layer_touch_impl(name);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_kavra_app_Llama_nativeLoad(JNIEnv * env, jclass, jstring path, jint n_ctx,
                                    jint n_threads, jboolean kv_q8, jboolean low_ram) {
    ensure_backend();
    std::string p = jstr(env, path);

    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    if (low_ram) {
        // Keep the weights in the read-only file mapping: repacking copies every
        // tensor into anonymous memory and makes layer streaming impossible.
        mp.use_extra_bufts = false;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode = LLAMA_LAZY_MODE_OFF;
        setenv("KAVRA_MMAP_NO_PREFETCH", "1", 1);
    } else {
        mp.load_mode = LLAMA_LOAD_MODE_AUTO;
    }

    llama_model * model = llama_model_load_from_file(p.c_str(), mp);
    unsetenv("KAVRA_MMAP_NO_PREFETCH");
    if (!model) {
        LOGE("model load failed: %s", p.c_str());
        return 0;
    }

    auto cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) (n_ctx > 0 ? n_ctx : 2048);
    cp.n_batch = std::min<uint32_t>(512, cp.n_ctx);
    cp.n_ubatch = std::min<uint32_t>(256, cp.n_batch);
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.no_perf = false;
    if (kv_q8) {
        cp.type_k = GGML_TYPE_Q8_0;
        cp.type_v = GGML_TYPE_Q8_0;
    }

    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }

    auto * e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    e->low_ram = low_ram;

    if (low_ram) {
        std::lock_guard<std::mutex> lk(g_stream_mu);
        g_stream = new LayerStream();
        g_stream->start(p.c_str());
        if (g_stream->layers.empty()) {
            delete g_stream;
            g_stream = nullptr;
        }
    }
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT void JNICALL
Java_com_kavra_app_Llama_nativeFree(JNIEnv *, jclass, jlong h) {
    Engine * e = eng(h);
    if (!e) return;
    e->stop = true;
    while (e->busy) { /* wait for generation to end */ }
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    {
        std::lock_guard<std::mutex> lk(g_stream_mu);
        if (g_stream) {
            g_stream->stop();
            delete g_stream;
            g_stream = nullptr;
        }
    }
    delete e;
}

extern "C" JNIEXPORT void JNICALL
Java_com_kavra_app_Llama_nativeStop(JNIEnv *, jclass, jlong h) {
    Engine * e = eng(h);
    if (e) e->stop = true;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_kavra_app_Llama_nativeInfo(JNIEnv * env, jclass, jlong h) {
    Engine * e = eng(h);
    if (!e) return env->NewStringUTF("");
    char desc[256] = {0};
    llama_model_desc(e->model, desc, sizeof(desc));
    char buf[512];
    snprintf(buf, sizeof(buf), "%s|%llu|%llu|%d",
             desc,
             (unsigned long long) llama_model_n_params(e->model),
             (unsigned long long) llama_model_size(e->model),
             (int) llama_n_ctx(e->ctx));
    return env->NewStringUTF(buf);
}

/** llama.cpp build + CPU/backend features, for the troubleshoot screen. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_kavra_app_Llama_nativeBuildInfo(JNIEnv * env, jclass) {
    const char * info = llama_print_system_info();
    return env->NewStringUTF(info ? info : "");
}

/** Memory figures from the native process (mmap pages included). */
extern "C" JNIEXPORT jstring JNICALL
Java_com_kavra_app_Llama_nativeStats(JNIEnv * env, jclass) {
    std::string s = mem_stats();
    return env->NewStringUTF(s.c_str());
}

/** Token count for a plain string, used by the UI to trim chat history. */
extern "C" JNIEXPORT jint JNICALL
Java_com_kavra_app_Llama_nativeCountTokens(JNIEnv * env, jclass, jlong h, jstring text) {
    Engine * e = eng(h);
    if (!e || !e->vocab || !text) return -1;
    std::string s = jstr(env, text);
    int n = -llama_tokenize(e->vocab, s.c_str(), s.size(), nullptr, 0, true, true);
    return n > 0 ? n : 0;
}

/** Context window size the model was loaded with. */
extern "C" JNIEXPORT jint JNICALL
Java_com_kavra_app_Llama_nativeContextSize(JNIEnv *, jclass, jlong h) {
    Engine * e = eng(h);
    if (!e || !e->ctx) return 0;
    return (jint) llama_n_ctx(e->ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_kavra_app_Llama_nativeGenerate(
        JNIEnv * env, jclass, jlong h,
        jobjectArray roles, jobjectArray contents,
        jint max_tokens, jfloat temp, jfloat top_p, jobject cb) {

    Engine * e = eng(h);
    if (!e || !e->ctx) {
        emit_error(env, cb, "Model yüklü değil");
        return;
    }
    if (e->busy.exchange(true)) {
        emit_error(env, cb, "Zaten üretim sürüyor");
        return;
    }
    e->stop = false;

    std::lock_guard<std::mutex> lock(e->mu);

    auto finish = [&](const std::string & stats) {
        emit_finished(env, cb, stats);
        e->busy = false;
    };

    // Build chat prompt using the model's own template when available.
    jsize n_msg = roles ? env->GetArrayLength(roles) : 0;
    std::vector<std::string> role_store, content_store;
    std::vector<llama_chat_message> msgs;
    role_store.reserve(n_msg);
    content_store.reserve(n_msg);
    for (jsize i = 0; i < n_msg; i++) {
        auto r = (jstring) env->GetObjectArrayElement(roles, i);
        auto c = (jstring) env->GetObjectArrayElement(contents, i);
        role_store.push_back(jstr(env, r));
        content_store.push_back(jstr(env, c));
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }
    for (jsize i = 0; i < n_msg; i++) {
        msgs.push_back({role_store[i].c_str(), content_store[i].c_str()});
    }

    const char * tmpl = llama_model_chat_template(e->model, nullptr);
    int32_t need = -1;
    if (tmpl) {
        need = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, nullptr, 0);
    }
    if (need < 0) {
        // Unknown/incompatible template: the tokenizer was trained with ChatML,
        // so fall back to the built-in chatml renderer.
        tmpl = "chatml";
        need = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, nullptr, 0);
    }
    if (need < 0) {
        emit_error(env, cb, "Sohbet şablonu uygulanamadı");
        e->busy = false;
        return;
    }
    std::string prompt(need, '\0');
    int32_t wrote = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, prompt.data(), need);
    if (wrote < 0) {
        emit_error(env, cb, "Sohbet şablonu uygulanamadı");
        e->busy = false;
        return;
    }
    prompt.resize(wrote);

    // Tokenize
    int n_prompt = -llama_tokenize(e->vocab, prompt.c_str(), prompt.size(), nullptr, 0, true, true);
    if (n_prompt <= 0) {
        emit_error(env, cb, "İstem tokenize edilemedi");
        e->busy = false;
        return;
    }
    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(e->vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true) < 0) {
        emit_error(env, cb, "İstem tokenize edilemedi");
        e->busy = false;
        return;
    }

    const uint32_t n_ctx = llama_n_ctx(e->ctx);
    if ((uint32_t) n_prompt + (uint32_t) max_tokens >= n_ctx) {
        emit_error(env, cb, "Bağlam dolu: istem " + std::to_string(n_prompt) +
                            " token, bağlam " + std::to_string(n_ctx));
        e->busy = false;
        return;
    }

    // ---- prefix reuse: keep the KV of the longest common prefix ----
    size_t common = 0;
    while (common < e->cache.size() && common < (size_t) n_prompt &&
           e->cache[common] == tokens[common]) {
        common++;
    }
    // Always feed at least the last prompt token so we get fresh logits.
    if (common == (size_t) n_prompt) common = (size_t) n_prompt - 1;

    auto mem = llama_get_memory(e->ctx);
    if (common == 0) {
        llama_memory_clear(mem, true);
        e->cache.clear();
    } else if (common < e->cache.size()) {
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) common, -1)) {
            llama_memory_clear(mem, true);
            e->cache.clear();
            common = 0;
        } else {
            e->cache.resize(common);
        }
    }

    auto sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
            llama_vocab_n_tokens(e->vocab), 64, 1.10f, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    llama_batch_ext * batch = llama_batch_ext_init(e->ctx);
    llama_batch_ext_clear(batch);

    const auto t0 = std::chrono::steady_clock::now();
    int generated = 0;
    std::string out;

    // llama_process() rejects batches larger than n_batch, so the prompt is
    // fed in chunks.  Logits are only requested for the very last token.
    const int n_batch = (int) std::max<uint32_t>(1, llama_n_batch(e->ctx));
    bool prefill_failed = false;
    for (int i = (int) common; i < n_prompt; i += n_batch) {
        const int end = std::min((int) n_prompt, i + n_batch);
        llama_batch_ext_clear(batch);
        for (int j = i; j < end; j++) {
            int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[j]);
            llama_pos pos = j;
            llama_batch_ext_set_pos(batch, idx, &pos);
        }
        llama_batch_ext_set_output_logits(batch, end - 1 - i, end == n_prompt);
        if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            prefill_failed = true;
            break;
        }
    }

    if (prefill_failed) {
        emit_error(env, cb, "İstem işlenemedi (llama_process)");
        llama_memory_clear(mem, true);
        e->cache.clear();
        llama_batch_ext_free(batch);
        llama_sampler_free(smpl);
        e->busy = false;
        return;
    }
    e->cache.assign(tokens.begin(), tokens.end());

    const auto t1 = std::chrono::steady_clock::now();
    double prompt_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();

    int n_pos = n_prompt;
    std::string pending; // bytes held back until a full UTF-8 character arrives
    while (generated < max_tokens && !e->stop.load()) {
        llama_token id = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, id)) break;

        char buf[256];
        int n = llama_token_to_piece(e->vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            pending.append(buf, n);
            size_t cut = utf8_complete_prefix(pending);
            if (cut > 0) {
                std::string ready = pending.substr(0, cut);
                pending.erase(0, cut);
                out += ready;
                emit_token(env, cb, ready);
            }
        }

        llama_batch_ext_clear(batch);
        int32_t idx = llama_batch_ext_add_token(batch, 0, id);
        llama_pos pos = n_pos;
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, 0, true);

        if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            emit_error(env, cb, "Üretim hatası (llama_process)");
            break;
        }
        e->cache.push_back(id);
        n_pos++;
        generated++;
    }

    if (!pending.empty()) {
        out += pending;
        emit_token(env, cb, pending);
    }

    const auto t2 = std::chrono::steady_clock::now();
    double secs = std::chrono::duration<double>(t2 - t1).count();
    double tps = secs > 0 ? generated / secs : 0.0;

    llama_batch_ext_free(batch);
    llama_sampler_free(smpl);

    char stats[256];
    snprintf(stats, sizeof(stats),
             "%d token · %.1f tok/s · istem %.0f ms · önbellek %zu/%d",
             generated, tps, prompt_ms, common, n_prompt);
    finish(stats);
}
