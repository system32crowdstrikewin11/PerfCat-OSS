/*
 * perfcat_mali.c - Clean-room MIT JNI reader for Arm Mali CSF GPUs via /dev/mali0.
 * Provides unprivileged GPU usage (%) and back-to-back pair-verified live/max clock (MHz).
 */
#include <fcntl.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#define MALI_KBASE_TYPE 0x80
#define MALI_HWCNT_TYPE 0xBE
#define MALI_RING_BUFS  4

typedef struct { uint16_t major; uint16_t minor; } MaliVerCheck;
typedef struct { uint32_t create_flags; } MaliSetFlags;
typedef struct { uint64_t buffer; uint32_t size; uint32_t flags; } MaliGpuProps;
typedef struct { uint32_t buffer_count, fe_bm, shader_bm, tiler_bm, mmu_l2_bm; } MaliReaderSetup;
typedef union {
    struct { uint32_t request_flags; uint32_t pad[7]; } in;
    struct { uint64_t sec; uint32_t nsec; uint32_t pad; uint64_t timestamp; uint64_t cycles; } out;
} MaliTimeInfo;
typedef struct { uint64_t top; uint64_t shader_cores; } MaliRdCycles;
typedef struct { uint64_t timestamp; uint32_t event_id; uint32_t buffer_idx; MaliRdCycles cycles; } MaliRdMeta;

#define MALI_IOCTL_VER_CSF   _IOWR(MALI_KBASE_TYPE, 52, MaliVerCheck)
#define MALI_IOCTL_SET_FLAGS _IOW(MALI_KBASE_TYPE, 1, MaliSetFlags)
#define MALI_IOCTL_GPUPROPS  _IOW(MALI_KBASE_TYPE, 3, MaliGpuProps)
#define MALI_IOCTL_HWCNT     _IOW(MALI_KBASE_TYPE, 8, MaliReaderSetup)
#define MALI_IOCTL_TIMEINFO  _IOWR(MALI_KBASE_TYPE, 50, MaliTimeInfo)

#define MALI_RD_HWVER    _IOR(MALI_HWCNT_TYPE, 0x00, uint32_t)
#define MALI_RD_BUFSIZE  _IOR(MALI_HWCNT_TYPE, 0x01, uint32_t)
#define MALI_RD_DUMP     _IOW(MALI_HWCNT_TYPE, 0x10, uint32_t)
#define MALI_RD_GET_BUF  _IOR(MALI_HWCNT_TYPE, 0x20, MaliRdMeta)
#define MALI_RD_PUT_BUF  _IOW(MALI_HWCNT_TYPE, 0x21, MaliRdMeta)

#define MALI_TI_MONOTONIC (1u << 0)
#define MALI_TI_CYCLES    (1u << 2)

typedef struct {
    int fd;
    int rfd;
    uint8_t *map;
    uint32_t buf_sz;
    double max_mhz;
    double last_mhz;
    uint64_t prev_ts;
    int miss_cnt;
} MaliCtx;

static void destroy_ctx(MaliCtx *c) {
    if (!c) return;
    if (c->map && c->buf_sz > 0) munmap(c->map, (size_t)c->buf_sz * MALI_RING_BUFS);
    if (c->rfd >= 0) close(c->rfd);
    if (c->fd >= 0) close(c->fd);
    free(c);
}

static uint64_t read_max_khz(int fd) {
    MaliGpuProps props = {0, 0, 0};
    int need = ioctl(fd, MALI_IOCTL_GPUPROPS, &props);
    if (need <= 0 || need > 65536) return 0;
    uint8_t *buf = (uint8_t *)malloc((size_t)need);
    if (!buf) return 0;
    props.buffer = (uint64_t)(uintptr_t)buf;
    props.size = (uint32_t)need;
    int got = ioctl(fd, MALI_IOCTL_GPUPROPS, &props);
    uint64_t khz = 0;
    for (int off = 0; off + 4 <= got;) {
        uint32_t key = 0;
        memcpy(&key, buf + off, 4);
        off += 4;
        int sz = 1 << (key & 3u);
        if (off + sz > got) break;
        uint64_t val = 0;
        memcpy(&val, buf + off, (size_t)sz);
        off += sz;
        if ((key >> 2) == 6u) khz = val;
    }
    free(buf);
    return khz;
}

static double pair_mhz(const MaliTimeInfo *x, const MaliTimeInfo *y, double max_mhz) {
    double dt_ns = (double)(y->out.sec - x->out.sec) * 1e9 + ((double)y->out.nsec - (double)x->out.nsec);
    if (dt_ns < 140000.0 || dt_ns > 550000.0 || y->out.cycles <= x->out.cycles) return -1.0;
    double mhz = ((double)(y->out.cycles - x->out.cycles) / dt_ns) * 1000.0;
    return (mhz >= 50.0 && mhz <= max_mhz * 1.05) ? mhz : -1.0;
}

static double sample_clock_mhz(int fd, double max_mhz) {
    double verified[6];
    int vcnt = 0;
    double unverified_best = -1.0;

    for (int i = 0; i < 14; i++) {
        if (i > 0) usleep(1100);
        MaliTimeInfo a, b, c;
        memset(&a, 0, sizeof(a));
        memset(&b, 0, sizeof(b));
        memset(&c, 0, sizeof(c));
        a.in.request_flags = MALI_TI_MONOTONIC | MALI_TI_CYCLES;
        b.in.request_flags = MALI_TI_MONOTONIC | MALI_TI_CYCLES;
        c.in.request_flags = MALI_TI_MONOTONIC | MALI_TI_CYCLES;
        if (ioctl(fd, MALI_IOCTL_TIMEINFO, &a) != 0) continue;
        usleep(250);
        if (ioctl(fd, MALI_IOCTL_TIMEINFO, &b) != 0) continue;
        usleep(250);
        if (ioctl(fd, MALI_IOCTL_TIMEINFO, &c) != 0) continue;

        double m1 = pair_mhz(&a, &b, max_mhz);
        double m2 = pair_mhz(&b, &c, max_mhz);
        if (m1 > unverified_best) unverified_best = m1;
        if (m2 > unverified_best) unverified_best = m2;

        if (m1 > 0.0 && m2 > 0.0) {
            double diff = (m1 > m2) ? (m1 - m2) : (m2 - m1);
            double avg = 0.5 * (m1 + m2);
            if (diff <= avg * 0.05 && vcnt < 6) {
                verified[vcnt++] = avg;
                if (vcnt >= 3) break;
            }
        }
    }

    if (vcnt > 0) {
        for (int i = 1; i < vcnt; i++) {
            double key = verified[i];
            int j = i - 1;
            while (j >= 0 && verified[j] > key) {
                verified[j + 1] = verified[j];
                j--;
            }
            verified[j + 1] = key;
        }
        return verified[vcnt / 2];
    }
    return unverified_best;
}

JNIEXPORT jlong JNICALL
Java_com_perfcat_app_root_MaliCsfCounters_nativeOpen(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    MaliCtx *c = (MaliCtx *)calloc(1, sizeof(MaliCtx));
    if (!c) return 0;
    c->fd = -1;
    c->rfd = -1;

    c->fd = open("/dev/mali0", O_RDWR | O_CLOEXEC);
    if (c->fd < 0) { destroy_ctx(c); return 0; }

    MaliVerCheck vc = {1, 20};
    if (ioctl(c->fd, MALI_IOCTL_VER_CSF, &vc) != 0) { destroy_ctx(c); return 0; }

    MaliSetFlags sf = {0};
    if (ioctl(c->fd, MALI_IOCTL_SET_FLAGS, &sf) != 0) { destroy_ctx(c); return 0; }

    uint64_t max_khz = read_max_khz(c->fd);
    if (max_khz < 50000ULL) { destroy_ctx(c); return 0; }
    c->max_mhz = (double)max_khz / 1000.0;

    MaliReaderSetup setup = {MALI_RING_BUFS, 0xffffffffu, 0, 0, 0};
    c->rfd = ioctl(c->fd, MALI_IOCTL_HWCNT, &setup);
    if (c->rfd < 0) { destroy_ctx(c); return 0; }

    uint32_t hwver = 0;
    if (ioctl(c->rfd, MALI_RD_HWVER, &hwver) != 0 || hwver != 5u ||
        ioctl(c->rfd, MALI_RD_BUFSIZE, &c->buf_sz) != 0 || c->buf_sz < 256u) {
        destroy_ctx(c);
        return 0;
    }

    void *m = mmap(NULL, (size_t)c->buf_sz * MALI_RING_BUFS, PROT_READ, MAP_PRIVATE, c->rfd, 0);
    if (m == MAP_FAILED) { destroy_ctx(c); return 0; }
    c->map = (uint8_t *)m;
    return (jlong)(intptr_t)c;
}

JNIEXPORT jboolean JNICALL
Java_com_perfcat_app_root_MaliCsfCounters_nativeSample(JNIEnv *env, jclass cls, jlong ptr, jintArray out) {
    (void)cls;
    MaliCtx *c = (MaliCtx *)(intptr_t)ptr;
    if (!c || !out || (*env)->GetArrayLength(env, out) < 3) return JNI_FALSE;

    if (ioctl(c->rfd, MALI_RD_DUMP, 0) != 0) return JNI_FALSE;
    MaliRdMeta meta;
    memset(&meta, 0, sizeof(meta));
    if (ioctl(c->rfd, MALI_RD_GET_BUF, &meta) != 0 || meta.buffer_idx >= MALI_RING_BUFS) return JNI_FALSE;

    const uint32_t *vals = (const uint32_t *)(c->map + (size_t)meta.buffer_idx * c->buf_sz);
    uint64_t active_cyc = vals[4];
    ioctl(c->rfd, MALI_RD_PUT_BUF, &meta);

    double interval_sec = 0.0;
    if (c->prev_ts != 0 && meta.timestamp > c->prev_ts) {
        interval_sec = (double)(meta.timestamp - c->prev_ts) / 1e9;
    }
    c->prev_ts = meta.timestamp;

    double clk = sample_clock_mhz(c->fd, c->max_mhz);
    double floor_mhz = (interval_sec > 0.05 && active_cyc > 0) ? ((double)active_cyc / (interval_sec * 1e6)) : 0.0;
    if (floor_mhz > c->max_mhz) floor_mhz = c->max_mhz;

    if (clk > 0.0) {
        c->last_mhz = (floor_mhz > clk) ? floor_mhz : clk;
        c->miss_cnt = 0;
    } else if (active_cyc > 0) {
        c->miss_cnt++;
        if (floor_mhz > c->last_mhz) {
            c->last_mhz = floor_mhz;
        } else if (c->miss_cnt >= 2) {
            c->last_mhz = (floor_mhz >= 50.0) ? floor_mhz : 0.0;
        }
    } else {
        c->miss_cnt++;
        c->last_mhz = 0.0;
    }

    jint res[3];
    res[0] = -1;
    res[1] = (c->last_mhz > 0.0) ? (jint)(c->last_mhz + 0.5) : -1;
    res[2] = (jint)(c->max_mhz + 0.5);

    if (interval_sec > 0.05) {
        double ref_mhz = (c->last_mhz > 0.0) ? c->last_mhz : c->max_mhz;
        double pct = ((double)active_cyc / (ref_mhz * 1e6 * interval_sec)) * 100.0;
        if (pct < 0.0) pct = 0.0;
        if (pct > 100.0) pct = 100.0;
        res[0] = (jint)(pct + 0.5);
    }
    (*env)->SetIntArrayRegion(env, out, 0, 3, res);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_perfcat_app_root_MaliCsfCounters_nativeClose(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env; (void)cls;
    destroy_ctx((MaliCtx *)(intptr_t)ptr);
}
