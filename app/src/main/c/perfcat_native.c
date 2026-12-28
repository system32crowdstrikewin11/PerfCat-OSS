/*
 * perfcat_native.c - Ultra-lightweight persistent telemetry & sysfs daemon for PerfCat v6
 * Supports MediaTek (Mali/gpufreqv2/dvfsrc), Qualcomm (Adreno KGSL), and Samsung Exynos (Mali/Xclipse sgpu).
 * Works under BOTH Root (uid=0) and Shizuku ADB Shell (uid=2000) with zero shell forks.
 */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <signal.h>
#include <stdint.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <unistd.h>

#define MAX_CPUS 12

static char g_gpu_vendor[32]   = "unknown"; /* mtk_mali | qcom_kgsl | exynos | powervr | devfreq */
static char g_mali_dir[320]    = "";
static char g_gpu_cur[320]     = "";
static char g_gpu_cur_alt[320] = "";
static char g_gpu_min[320]     = "";
static char g_gpu_max[320]     = "";
static char g_gpu_gov[320]     = "";
static char g_gpu_load[320]    = "";
static char g_gpu_load_alt[320]= ""; /* e.g. kgsl gpubusy ("busy total") */
static char g_gpu_info[160]    = "";
static char g_gpufreq_st[128]  = "";
static char g_gpufreq_v1[128]  = "";
static char g_gpufreq_opp[128] = "";
static char g_gpufreq_opp_freq[128] = "";
static unsigned long long g_v1_min_khz = 0;
static unsigned long long g_v1_max_khz = 0;
static char g_pvr_status[128]  = "";
static char g_ddr_dir[320]     = "";
static char g_dvfsrc_dump[320] = "";
static char g_ufs_dir[320]     = "";
static char g_ufs_clk[320]     = "";
static char g_tz_cpu[256]      = "";
static char g_tz_gpu[256]      = "";
static char g_tz_ddr[256]      = "";
static char g_tz_soc[256]      = "";
static int  g_cpu_count        = 8;
static char g_clusters[128]    = "";
static int  g_probed           = 0;

static unsigned long long g_prev_tot[MAX_CPUS + 1];
static unsigned long long g_prev_idle[MAX_CPUS + 1];

typedef struct {
    int pid;
    unsigned long long ticks;
} PidTick;

#define MAX_PROCS 2048
static PidTick g_prev_procs[MAX_PROCS];
static int g_prev_proc_cnt = 0;
static unsigned long long g_prev_proc_cpu_tot = 0;

#define MAX_THREADS 512
static int g_last_th_pid = -1;
static PidTick g_prev_th[MAX_THREADS];
static int g_prev_th_cnt = 0;
static unsigned long long g_prev_th_cpu_tot = 0;

static int read_small_file(const char *path, char *buf, size_t cap) {
    if (!path || !path[0]) {
        if (cap > 0) buf[0] = '\0';
        return -1;
    }
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        if (cap > 0) buf[0] = '\0';
        return -1;
    }
    ssize_t n = read(fd, buf, cap - 1);
    close(fd);
    if (n < 0) {
        buf[0] = '\0';
        return -1;
    }
    buf[n] = '\0';
    return (int)n;
}

static void trim_inplace(char *s) {
    char *p = s;
    while (*p && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) p++;
    if (p != s) memmove(s, p, strlen(p) + 1);
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == ' ' || s[len - 1] == '\t' || s[len - 1] == '\r' || s[len - 1] == '\n')) {
        s[--len] = '\0';
    }
}

static void first_line(char *s) {
    char *nl = strchr(s, '\n');
    if (nl) *nl = '\0';
    trim_inplace(s);
}

static int dir_exists(const char *path) {
    struct stat st;
    return stat(path, &st) == 0 && S_ISDIR(st.st_mode);
}

/* Actually tests open()+read()>=1 byte so SELinux-blocked 0444 sysfs nodes are skipped! */
static int file_readable(const char *path) {
    char tmp[16];
    return read_small_file(path, tmp, sizeof(tmp)) > 0;
}

static int file_writable(const char *path) {
    return access(path, W_OK) == 0;
}

static void to_lower_copy(const char *src, char *dst, size_t cap) {
    size_t i = 0;
    for (; src[i] && i + 1 < cap; i++) dst[i] = (char)tolower((unsigned char)src[i]);
    dst[i] = '\0';
}

static void scan_devfreq_match(const char *needle, char *out, size_t cap) {
    if (out[0] != '\0') return;
    DIR *d = opendir("/sys/class/devfreq");
    if (!d) return;
    struct dirent *de;
    char low[256];
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] == '.') continue;
        to_lower_copy(de->d_name, low, sizeof(low));
        if (strstr(low, needle)) {
            snprintf(out, cap, "/sys/class/devfreq/%.200s", de->d_name);
            break;
        }
    }
    closedir(d);
}

static void scan_devfreq_leaf(const char *needle, const char *leaf, char *out, size_t cap) {
    if (out[0] != '\0') return;
    DIR *d = opendir("/sys/class/devfreq");
    if (!d) return;
    struct dirent *de;
    char low[256], cand[384];
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] == '.') continue;
        to_lower_copy(de->d_name, low, sizeof(low));
        if (strstr(low, needle)) {
            snprintf(cand, sizeof(cand), "/sys/class/devfreq/%.200s/%.64s", de->d_name, leaf);
            if (file_readable(cand)) {
                snprintf(out, cap, "%.319s", cand);
                break;
            }
        }
    }
    closedir(d);
}

static void scan_platform_file(const char *substr, const char *leaf, char *out, size_t cap) {
    if (out[0] != '\0') return;
    static const char *bases[] = { "/sys/devices/platform", "/sys/devices/platform/soc", NULL };
    for (int b = 0; bases[b] && !out[0]; b++) {
        DIR *d = opendir(bases[b]);
        if (!d) continue;
        struct dirent *de;
        char low[256], cand[384];
        while ((de = readdir(d)) != NULL) {
            if (de->d_name[0] == '.') continue;
            to_lower_copy(de->d_name, low, sizeof(low));
            if (strstr(low, substr)) {
                snprintf(cand, sizeof(cand), "%.180s/%.120s/%.64s", bases[b], de->d_name, leaf);
                if (file_readable(cand)) {
                    snprintf(out, cap, "%.319s", cand);
                    break;
                }
            }
        }
        closedir(d);
    }
}


static void scan_mali0_devfreq(char *dir_out, size_t dir_cap, char *cur_out, size_t cur_cap) {
    DIR *d = opendir("/sys/class/misc/mali0/device/devfreq");
    if (!d) return;
    struct dirent *de;
    char dpath[320], cpath[384];
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] == '.') continue;
        snprintf(dpath, sizeof(dpath), "/sys/class/misc/mali0/device/devfreq/%.180s", de->d_name);
        if (!dir_exists(dpath)) continue;
        if (!dir_out[0]) snprintf(dir_out, dir_cap, "%s", dpath);
        if (!cur_out[0]) {
            snprintf(cpath, sizeof(cpath), "%.290s/cur_freq", dpath);
            if (file_readable(cpath)) snprintf(cur_out, cur_cap, "%.319s", cpath);
        }
        if (dir_out[0] && cur_out[0]) break;
    }
    closedir(d);
}

static unsigned long long parse_first_freq_val(const char *raw) {
    if (!raw || !raw[0]) return 0;
    const char *p = strchr(raw, '=');
    if (!p) p = strchr(raw, ':');
    p = p ? (p + 1) : raw;
    while (*p) {
        while (*p && !isdigit((unsigned char)*p)) p++;
        if (!*p) break;
        char *end = NULL;
        unsigned long long v = strtoull(p, &end, 10);
        if (v >= 50ULL) return v;
        if (!end || end == p) break;
        p = end;
    }
    return 0;
}

static int file_has_valid_freq(const char *path) {
    char buf[128];
    if (read_small_file(path, buf, sizeof(buf)) <= 0) return 0;
    first_line(buf);
    return parse_first_freq_val(buf) >= 50ULL;
}

static int file_has_valid_load(const char *path) {
    char buf[128];
    if (read_small_file(path, buf, sizeof(buf)) <= 0) return 0;
    first_line(buf);
    if (!buf[0]) return 0;
    /* Skip stub "-1" values returned by disabled /sys/module/ged/parameters/gpu_loading */
    if (buf[0] == '-' && isdigit((unsigned char)buf[1])) return 0;
    for (const char *p = buf; *p; p++) {
        if (isdigit((unsigned char)*p)) return 1;
    }
    return 0;
}

static void pick_gpu_cur_candidate(const char *path) {
    if (!path || !path[0] || !file_readable(path)) return;
    if (g_gpu_cur[0] && strcmp(g_gpu_cur, path) == 0) return;
    if (g_gpu_cur_alt[0] && strcmp(g_gpu_cur_alt, path) == 0) return;
    if (!g_gpu_cur[0]) {
        snprintf(g_gpu_cur, sizeof(g_gpu_cur), "%s", path);
    } else if (!file_has_valid_freq(g_gpu_cur) && file_has_valid_freq(path)) {
        if (!g_gpu_cur_alt[0]) snprintf(g_gpu_cur_alt, sizeof(g_gpu_cur_alt), "%s", g_gpu_cur);
        snprintf(g_gpu_cur, sizeof(g_gpu_cur), "%s", path);
    } else if (!g_gpu_cur_alt[0]) {
        snprintf(g_gpu_cur_alt, sizeof(g_gpu_cur_alt), "%s", path);
    }
}

static void find_dvfsrc_dump_in(const char *base_dir) {
    if (g_dvfsrc_dump[0] != '\0') return;
    char cand[320];
    snprintf(cand, sizeof(cand), "%.260s/dvfsrc_dump", base_dir);
    if (file_readable(cand)) {
        snprintf(g_dvfsrc_dump, sizeof(g_dvfsrc_dump), "%s", cand);
        return;
    }
    DIR *d = opendir(base_dir);
    if (!d) return;
    struct dirent *de;
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] == '.') continue;
        snprintf(cand, sizeof(cand), "%.200s/%.80s/dvfsrc_dump", base_dir, de->d_name);
        if (file_readable(cand)) {
            snprintf(g_dvfsrc_dump, sizeof(g_dvfsrc_dump), "%s", cand);
            break;
        }
    }
    closedir(d);
}

static void scan_platform_dvfsrc(void) {
    if (g_dvfsrc_dump[0] != '\0') return;
    static const char *bases[] = { "/sys/devices/platform", "/sys/devices/platform/soc", NULL };
    for (int b = 0; bases[b] && !g_dvfsrc_dump[0]; b++) {
        DIR *d = opendir(bases[b]);
        if (!d) continue;
        struct dirent *de;
        char low[256], dirpath[320];
        while ((de = readdir(d)) != NULL && !g_dvfsrc_dump[0]) {
            if (de->d_name[0] == '.') continue;
            to_lower_copy(de->d_name, low, sizeof(low));
            if (strstr(low, "dvfsrc")) {
                snprintf(dirpath, sizeof(dirpath), "%.180s/%.120s", bases[b], de->d_name);
                find_dvfsrc_dump_in(dirpath);
            }
        }
        closedir(d);
    }
}

static void parse_gpufreq_v1_opp_bounds(void) {
    if (!g_gpufreq_opp[0]) return;
    char buf[8192];
    if (read_small_file(g_gpufreq_opp, buf, sizeof(buf)) <= 0) return;
    unsigned long long mn = 0, mx = 0;
    char *save = NULL;
    char *line = strtok_r(buf, "\n", &save);
    while (line) {
        char low[256];
        to_lower_copy(line, low, sizeof(low));
        char *fp = strstr(low, "freq");
        if (fp) {
            char *p = line + (fp - low) + 4;
            while (*p && !isdigit((unsigned char)*p)) p++;
            if (*p) {
                unsigned long long v = strtoull(p, NULL, 10);
                if (v >= 50000ULL && v <= 5000000ULL) {
                    if (mn == 0 || v < mn) mn = v;
                    if (v > mx) mx = v;
                }
            }
        }
        line = strtok_r(NULL, "\n", &save);
    }
    g_v1_min_khz = mn;
    g_v1_max_khz = mx;
}

static void probe_cpu_count(void) {
    int cnt = 0;
    char p[160], buf[128];
    for (int i = 0; i < MAX_CPUS; i++) {
        snprintf(p, sizeof(p), "/sys/devices/system/cpu/cpu%d", i);
        if (dir_exists(p)) cnt = i + 1;
    }
    if (cnt >= 1 && cnt <= MAX_CPUS) g_cpu_count = cnt;
    else g_cpu_count = 8;

    /* Discover dynamic CPU cluster topology from cpufreq policyN/related_cpus */
    g_clusters[0] = '\0';
    int seen_mask = 0;
    for (int i = 0; i < g_cpu_count; i++) {
        if (seen_mask & (1 << i)) continue;
        snprintf(p, sizeof(p), "/sys/devices/system/cpu/cpufreq/policy%d/related_cpus", i);
        if (read_small_file(p, buf, sizeof(buf)) > 0) {
            first_line(buf);
            int first = -1, last = -1;
            char *q = buf;
            while (*q) {
                while (*q && !isdigit((unsigned char)*q)) q++;
                if (!*q) break;
                int c = (int)strtol(q, &q, 10);
                if (c >= 0 && c < MAX_CPUS) {
                    seen_mask |= (1 << c);
                    if (first < 0 || c < first) first = c;
                    if (c > last) last = c;
                }
            }
            if (first >= 0) {
                char seg[24];
                if (first == last) snprintf(seg, sizeof(seg), "%d", first);
                else snprintf(seg, sizeof(seg), "%d-%d", first, last);
                if (g_clusters[0] && strlen(g_clusters) + strlen(seg) + 2 < sizeof(g_clusters)) {
                    strcat(g_clusters, ",");
                }
                if (strlen(g_clusters) + strlen(seg) + 1 < sizeof(g_clusters)) {
                    strcat(g_clusters, seg);
                }
            }
        }
    }
}

static void probe_gpu(void) {
    int is_qcom = dir_exists("/sys/class/kgsl/kgsl-3d0");

    /* 1. Qualcomm Adreno (KGSL) — test every direct, devfreq, and platform/soc fallback! */
    if (is_qcom) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), "qcom_kgsl");
        if (dir_exists("/sys/class/kgsl/kgsl-3d0/devfreq")) {
            snprintf(g_mali_dir, sizeof(g_mali_dir), "/sys/class/kgsl/kgsl-3d0/devfreq");
        }
        static const char *q_cur[] = {
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            NULL
        };
        for (int i = 0; q_cur[i] && !g_gpu_cur[0]; i++) {
            if (file_readable(q_cur[i])) snprintf(g_gpu_cur, sizeof(g_gpu_cur), "%s", q_cur[i]);
        }
        if (!g_gpu_cur[0]) scan_devfreq_leaf("kgsl", "cur_freq", g_gpu_cur, sizeof(g_gpu_cur));
        if (!g_gpu_cur[0]) scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpuclk", g_gpu_cur, sizeof(g_gpu_cur));
        if (!g_gpu_cur[0]) scan_platform_file("kgsl", "kgsl/kgsl-3d0/clock_mhz", g_gpu_cur, sizeof(g_gpu_cur));

        static const char *q_min[] = {
            "/sys/class/kgsl/kgsl-3d0/devfreq/min_freq",
            "/sys/class/kgsl/kgsl-3d0/min_clock_mhz",
            NULL
        };
        for (int i = 0; q_min[i] && !g_gpu_min[0]; i++) {
            if (file_readable(q_min[i])) snprintf(g_gpu_min, sizeof(g_gpu_min), "%s", q_min[i]);
        }
        if (!g_gpu_min[0]) scan_devfreq_leaf("kgsl", "min_freq", g_gpu_min, sizeof(g_gpu_min));

        static const char *q_max[] = {
            "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
            "/sys/class/kgsl/kgsl-3d0/max_clock_mhz",
            "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
            NULL
        };
        for (int i = 0; q_max[i] && !g_gpu_max[0]; i++) {
            if (file_readable(q_max[i])) snprintf(g_gpu_max, sizeof(g_gpu_max), "%s", q_max[i]);
        }
        if (!g_gpu_max[0]) scan_devfreq_leaf("kgsl", "max_freq", g_gpu_max, sizeof(g_gpu_max));

        if (file_readable("/sys/class/kgsl/kgsl-3d0/devfreq/governor")) {
            snprintf(g_gpu_gov, sizeof(g_gpu_gov), "/sys/class/kgsl/kgsl-3d0/devfreq/governor");
        } else {
            scan_devfreq_leaf("kgsl", "governor", g_gpu_gov, sizeof(g_gpu_gov));
        }

        static const char *q_load[] = {
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
            NULL
        };
        for (int i = 0; q_load[i] && !g_gpu_load[0]; i++) {
            if (file_readable(q_load[i])) snprintf(g_gpu_load, sizeof(g_gpu_load), "%s", q_load[i]);
        }
        if (!g_gpu_load[0]) scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpu_busy_percentage", g_gpu_load, sizeof(g_gpu_load));
        if (!g_gpu_load[0]) scan_devfreq_leaf("kgsl", "gpu_load", g_gpu_load, sizeof(g_gpu_load));

        if (file_readable("/sys/class/kgsl/kgsl-3d0/gpubusy")) {
            snprintf(g_gpu_load_alt, sizeof(g_gpu_load_alt), "/sys/class/kgsl/kgsl-3d0/gpubusy");
        } else {
            scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpubusy", g_gpu_load_alt, sizeof(g_gpu_load_alt));
        }
        if (!g_tz_gpu[0] && file_readable("/sys/class/kgsl/kgsl-3d0/temp")) {
            snprintf(g_tz_gpu, sizeof(g_tz_gpu), "/sys/class/kgsl/kgsl-3d0/temp");
        }
        if (g_gpu_cur[0] || g_gpu_load[0] || g_gpu_load_alt[0]) return;
    }

    /* 2. MediaTek Mali / Samsung Exynos (Xclipse sgpu + DRM) / Imagination PowerVR / Generic Devfreq */
    static const char *mali_cands[] = {
        "/sys/devices/platform/soc/13000000.mali/devfreq/13000000.mali",
        "/sys/devices/platform/13000000.mali/devfreq/13000000.mali",
        "/sys/class/devfreq/13000000.mali",
        "/sys/devices/platform/1c500000.mali",
        "/sys/devices/platform/28000000.mali",
        "/sys/class/devfreq/gpufreq",
        NULL
    };
    for (int i = 0; mali_cands[i]; i++) {
        if (dir_exists(mali_cands[i])) {
            snprintf(g_mali_dir, sizeof(g_mali_dir), "%s", mali_cands[i]);
            break;
        }
    }
    scan_devfreq_match("kgsl",    g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("mali",    g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("sgpu",    g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("powervr", g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("pvr",     g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("rgx",     g_mali_dir, sizeof(g_mali_dir));
    scan_devfreq_match("gpu",     g_mali_dir, sizeof(g_mali_dir));
    {
        char m0_cur[320] = "";
        scan_mali0_devfreq(g_mali_dir, sizeof(g_mali_dir), m0_cur, sizeof(m0_cur));
        if (m0_cur[0]) pick_gpu_cur_candidate(m0_cur);
    }

    if (read_small_file("/sys/class/misc/mali0/device/gpuinfo", g_gpu_info, sizeof(g_gpu_info)) > 0) {
        first_line(g_gpu_info);
    }

    static const char *pvr_st_cands[] = {
        "/sys/kernel/debug/pvr/status",
        "/proc/pvr/status",
        NULL
    };
    for (int i = 0; pvr_st_cands[i] && !g_pvr_status[0]; i++) {
        if (file_readable(pvr_st_cands[i])) snprintf(g_pvr_status, sizeof(g_pvr_status), "%s", pvr_st_cands[i]);
    }

    int is_pvr = (g_pvr_status[0] != '\0') ||
                 dir_exists("/sys/module/pvrsrvkm") ||
                 dir_exists("/sys/class/pvr") ||
                 strstr(g_mali_dir, "pvr") != NULL ||
                 strstr(g_mali_dir, "rgx") != NULL ||
                 strstr(g_mali_dir, "powervr") != NULL;

    if (file_readable("/proc/gpufreq/gpufreq_var_dump")) {
        snprintf(g_gpufreq_v1, sizeof(g_gpufreq_v1), "/proc/gpufreq/gpufreq_var_dump");
    }
    if (file_readable("/proc/gpufreq/gpufreq_opp_dump")) {
        snprintf(g_gpufreq_opp, sizeof(g_gpufreq_opp), "/proc/gpufreq/gpufreq_opp_dump");
        parse_gpufreq_v1_opp_bounds();
    }
    if (file_readable("/proc/gpufreq/gpufreq_opp_freq")) {
        snprintf(g_gpufreq_opp_freq, sizeof(g_gpufreq_opp_freq), "/proc/gpufreq/gpufreq_opp_freq");
    }

    if (file_readable("/proc/gpufreqv2/gpufreq_status")) {
        snprintf(g_gpufreq_st, sizeof(g_gpufreq_st), "/proc/gpufreqv2/gpufreq_status");
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), is_pvr ? "powervr" : "mtk_mali");
    } else if (g_gpufreq_v1[0] || g_gpufreq_opp[0] || g_gpufreq_opp_freq[0] || dir_exists("/sys/kernel/ged/hal") || dir_exists("/sys/kernel/debug/ged/hal")) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), is_pvr ? "powervr" : "mtk_mali");
    } else if (strstr(g_mali_dir, "kgsl") != NULL) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), "qcom_kgsl");
    } else if (is_pvr) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), "powervr");
    } else if (dir_exists("/sys/kernel/gpu") || strstr(g_mali_dir, "sgpu") != NULL) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), "exynos");
    } else if (g_mali_dir[0] || g_gpu_info[0]) {
        snprintf(g_gpu_vendor, sizeof(g_gpu_vendor), g_gpu_info[0] ? "mtk_mali" : "devfreq");
    }

    if (file_readable("/sys/kernel/gpu/gpu_clock")) pick_gpu_cur_candidate("/sys/kernel/gpu/gpu_clock");
    if (file_readable("/sys/kernel/gpu/gpu_min_clock")) snprintf(g_gpu_min, sizeof(g_gpu_min), "/sys/kernel/gpu/gpu_min_clock");
    if (file_readable("/sys/kernel/gpu/gpu_max_clock")) snprintf(g_gpu_max, sizeof(g_gpu_max), "/sys/kernel/gpu/gpu_max_clock");
    if (file_readable("/sys/kernel/gpu/gpu_governor")) snprintf(g_gpu_gov, sizeof(g_gpu_gov), "/sys/kernel/gpu/gpu_governor");

    if (g_mali_dir[0]) {
        char cand[384];
        snprintf(cand, sizeof(cand), "%.290s/cur_freq", g_mali_dir); pick_gpu_cur_candidate(cand);
        if (!g_gpu_min[0]) { snprintf(cand, sizeof(cand), "%.290s/min_freq", g_mali_dir); if (file_readable(cand)) snprintf(g_gpu_min, sizeof(g_gpu_min), "%.319s", cand); }
        if (!g_gpu_max[0]) { snprintf(cand, sizeof(cand), "%.290s/max_freq", g_mali_dir); if (file_readable(cand)) snprintf(g_gpu_max, sizeof(g_gpu_max), "%.319s", cand); }
        if (!g_gpu_gov[0]) { snprintf(cand, sizeof(cand), "%.290s/governor", g_mali_dir); if (file_readable(cand)) snprintf(g_gpu_gov, sizeof(g_gpu_gov), "%.319s", cand); }
    }
    /* MediaTek Helio / GED & legacy Mali direct GPU clock fallbacks (note MediaTek's official spelling: current_freqency!) */
    static const char *mtk_cur_cands[] = {
        "/sys/kernel/ged/hal/current_freqency",
        "/sys/kernel/ged/hal/current_frequency",
        "/sys/kernel/debug/ged/hal/current_freqency",
        "/sys/kernel/debug/ged/hal/current_frequency",
        "/d/ged/hal/current_freqency",
        "/sys/class/misc/mali0/device/cur_freq",
        "/sys/class/misc/mali0/device/clock",
        "/sys/kernel/debug/pvr/gpu_freq",
        NULL
    };
    for (int i = 0; mtk_cur_cands[i]; i++) {
        pick_gpu_cur_candidate(mtk_cur_cands[i]);
    }
    {
        char tmp_cur[320] = "";
        scan_devfreq_leaf("mali", "cur_freq", tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_devfreq_leaf("gpu",  "cur_freq", tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpuclk", tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("mali", "cur_freq", tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("mali", "clock",    tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("gpu",  "cur_freq", tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("sgpu", "clock",    tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("sgpu", "gpu_clock",tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("pvr",  "clock",    tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur); tmp_cur[0] = '\0';
        scan_platform_file("rgx",  "clock",    tmp_cur, sizeof(tmp_cur)); pick_gpu_cur_candidate(tmp_cur);
    }

    static const char *gpuload_cands[] = {
        "/sys/kernel/ged/hal/gpu_utilization",
        "/sys/kernel/debug/ged/hal/gpu_utilization",
        "/d/ged/hal/gpu_utilization",
        "/sys/kernel/gpu/gpu_busy",
        "/sys/class/drm/card0/device/gpu_busy_percent",
        "/sys/class/drm/card1/device/gpu_busy_percent",
        "/sys/class/drm/renderD128/device/gpu_busy_percent",
        "/sys/kernel/debug/pvr/gpu_utilization",
        "/sys/module/pvrsrvkm/parameters/gpu_utilization",
        "/sys/class/misc/mali0/device/utilization",
        "/proc/mali/utilization",
        "/sys/module/ged/parameters/gpu_loading",
        NULL
    };
    for (int i = 0; gpuload_cands[i] && !g_gpu_load[0]; i++) {
        if (file_has_valid_load(gpuload_cands[i])) snprintf(g_gpu_load, sizeof(g_gpu_load), "%s", gpuload_cands[i]);
    }
    if (!g_gpu_load[0]) scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpu_busy_percentage", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("mali", "utilization", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("sgpu", "utilization", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("sgpu", "gpu_busy", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("pvr",  "utilization", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("rgx",  "utilization", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("pvr",  "gpu_busy", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_platform_file("rgx",  "gpu_busy", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_devfreq_leaf("pvr",   "gpu_load", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_devfreq_leaf("rgx",   "gpu_load", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_devfreq_leaf("gpu",   "gpu_load", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load[0]) scan_devfreq_leaf("mali",  "gpu_load", g_gpu_load, sizeof(g_gpu_load));
    if (!g_gpu_load_alt[0]) scan_platform_file("kgsl", "kgsl/kgsl-3d0/gpubusy", g_gpu_load_alt, sizeof(g_gpu_load_alt));
}


static int parse_temp_milli(const char *raw, long long *out_val) {
    if (!raw || !raw[0]) return 0;
    const char *p = strchr(raw, '=');
    if (!p) p = strchr(raw, ':');
    p = p ? (p + 1) : raw;
    while (*p) {
        while (*p && !isdigit((unsigned char)*p) && *p != '-') p++;
        if (!*p) break;
        if (*p == '-' && !isdigit((unsigned char)p[1])) { p++; continue; }
        char *end = NULL;
        long long v = strtoll(p, &end, 10);
        if (!end || end == p) { p++; continue; }
        double c = (v > 1000LL || v < -1000LL) ? ((double)v / 1000.0)
                 : (v > 150LL || v < -150LL)   ? ((double)v / 10.0)
                                               : (double)v;
        if (c >= 1.0 && c <= 135.0) {
            if (out_val) *out_val = v;
            return 1;
        }
        p = end;
    }
    return 0;
}

static int file_has_valid_temp(const char *path) {
    char buf[256];
    if (read_small_file(path, buf, sizeof(buf)) <= 0) return 0;
    return parse_temp_milli(buf, NULL);
}

static int is_gpu_zone_name(const char *low) {
    if (!low || !low[0]) return 0;
    if (strstr(low, "step") != NULL) return 0;
    return strstr(low, "mtktsgpu") != NULL ||
           strstr(low, "gpu-thermal") != NULL ||
           strstr(low, "gpu_thermal") != NULL ||
           strstr(low, "gpu") != NULL ||
           strstr(low, "g3d") != NULL ||
           strstr(low, "mali") != NULL ||
           strstr(low, "mfg") != NULL ||
           strstr(low, "pvr") != NULL ||
           strstr(low, "rgx") != NULL;
}

static void scan_thermal_dir(const char *base_dir, char *cpu_fb, size_t cpu_fb_cap) {
    DIR *td = opendir(base_dir);
    if (!td) return;
    struct dirent *de;
    char path[320], tbuf[128], low[128], tpath[320];
    while ((de = readdir(td)) != NULL) {
        if (strncmp(de->d_name, "thermal_zone", 12) != 0) continue;
        snprintf(path, sizeof(path), "%.160s/%.120s/type", base_dir, de->d_name);
        if (read_small_file(path, tbuf, sizeof(tbuf)) <= 0) continue;
        first_line(tbuf);
        to_lower_copy(tbuf, low, sizeof(low));
        snprintf(tpath, sizeof(tpath), "%.160s/%.120s/temp", base_dir, de->d_name);
        if (!file_has_valid_temp(tpath)) continue;

        if (!g_tz_cpu[0] && (strstr(low, "cpu_big") || strstr(low, "prime") ||
            strcmp(low, "cpu-0") == 0 || strcmp(low, "big") == 0 || strstr(low, "big_therm") ||
            strstr(low, "cpuss-0") || strstr(low, "cpu-0-0") || strstr(low, "mtktscpu") ||
            strstr(low, "tsens_max") || strstr(low, "soc_therm"))) {
            snprintf(g_tz_cpu, sizeof(g_tz_cpu), "%.255s", tpath);
        } else if (!cpu_fb[0] && (strstr(low, "cpu") || strcmp(low, "mid") == 0 || strcmp(low, "little") == 0) && !strstr(low, "step")) {
            snprintf(cpu_fb, cpu_fb_cap, "%.255s", tpath);
        }
        if (!g_tz_gpu[0] && is_gpu_zone_name(low)) {
            snprintf(g_tz_gpu, sizeof(g_tz_gpu), "%.255s", tpath);
        }
        if (!g_tz_ddr[0] && (strstr(low, "ddr") || strstr(low, "dram"))) {
            snprintf(g_tz_ddr, sizeof(g_tz_ddr), "%.255s", tpath);
        }
        if (!g_tz_soc[0] && (strstr(low, "soc_max") || strstr(low, "soc_thermal") || strstr(low, "soc_therm") ||
            strstr(low, "ap_ntc") || strstr(low, "mtktsap") || strstr(low, "mtktsabb") || strstr(low, "tsallts") ||
            strstr(low, "xo-therm") || strstr(low, "quiet_therm") || strstr(low, "system_h") || strstr(low, "skin"))) {
            snprintf(g_tz_soc, sizeof(g_tz_soc), "%.255s", tpath);
        }
    }
    closedir(td);
}

static void scan_hwmon_gpu_temp(void) {
    if (g_tz_gpu[0]) return;
    DIR *hd = opendir("/sys/class/hwmon");
    if (!hd) return;
    struct dirent *hde;
    char hdir[280], npath[320], nbuf[128], nlow[128];
    while ((hde = readdir(hd)) != NULL && !g_tz_gpu[0]) {
        if (strncmp(hde->d_name, "hwmon", 5) != 0) continue;
        snprintf(hdir, sizeof(hdir), "/sys/class/hwmon/%.120s", hde->d_name);
        nlow[0] = '\0';
        snprintf(npath, sizeof(npath), "%.250s/name", hdir);
        if (read_small_file(npath, nbuf, sizeof(nbuf)) > 0) {
            first_line(nbuf);
            to_lower_copy(nbuf, nlow, sizeof(nlow));
        }
        int name_is_gpu = is_gpu_zone_name(nlow);
        DIR *sub = opendir(hdir);
        if (!sub) continue;
        struct dirent *sde;
        char tpath[352], lpath[352], lbuf[128], llow[128];
        while ((sde = readdir(sub)) != NULL && !g_tz_gpu[0]) {
            if (strncmp(sde->d_name, "temp", 4) != 0) continue;
            const char *suf = strstr(sde->d_name, "_input");
            if (!suf || suf[6] != '\0') continue;
            int label_is_gpu = name_is_gpu;
            if (!label_is_gpu) {
                size_t pref_len = (size_t)(suf - sde->d_name);
                if (pref_len < 32) {
                    snprintf(lpath, sizeof(lpath), "%.250s/%.*s_label", hdir, (int)pref_len, sde->d_name);
                    if (read_small_file(lpath, lbuf, sizeof(lbuf)) > 0) {
                        first_line(lbuf);
                        to_lower_copy(lbuf, llow, sizeof(llow));
                        label_is_gpu = is_gpu_zone_name(llow);
                    }
                }
            }
            if (!label_is_gpu) continue;
            snprintf(tpath, sizeof(tpath), "%.250s/%.80s", hdir, sde->d_name);
            if (file_has_valid_temp(tpath)) {
                snprintf(g_tz_gpu, sizeof(g_tz_gpu), "%.255s", tpath);
            }
        }
        closedir(sub);
    }
    closedir(hd);
}

static void scan_tmu_gpu_temp(void) {
    if (g_tz_gpu[0]) return;
    static const char *bases[] = { "/sys/devices/platform", "/sys/devices/platform/soc", NULL };
    for (int b = 0; bases[b] && !g_tz_gpu[0]; b++) {
        DIR *pd = opendir(bases[b]);
        if (!pd) continue;
        struct dirent *pde;
        char dlow[256], tdir[320];
        while ((pde = readdir(pd)) != NULL && !g_tz_gpu[0]) {
            if (pde->d_name[0] == '.') continue;
            to_lower_copy(pde->d_name, dlow, sizeof(dlow));
            if (strstr(dlow, "tmu") == NULL) continue;
            snprintf(tdir, sizeof(tdir), "%.180s/%.120s", bases[b], pde->d_name);
            int dir_is_gpu = is_gpu_zone_name(dlow);
            DIR *sub = opendir(tdir);
            if (!sub) continue;
            struct dirent *sde;
            char flow[128], fpath[384];
            char fb_temp[256] = "";
            while ((sde = readdir(sub)) != NULL && !g_tz_gpu[0]) {
                if (sde->d_name[0] == '.') continue;
                to_lower_copy(sde->d_name, flow, sizeof(flow));
                if (strstr(flow, "temp") == NULL) continue;
                snprintf(fpath, sizeof(fpath), "%.260s/%.100s", tdir, sde->d_name);
                if (!file_has_valid_temp(fpath)) continue;
                if (dir_is_gpu || is_gpu_zone_name(flow)) {
                    snprintf(g_tz_gpu, sizeof(g_tz_gpu), "%.255s", fpath);
                } else if (!fb_temp[0] && (strcmp(flow, "curr_temp") == 0 || strcmp(flow, "temp") == 0)) {
                    snprintf(fb_temp, sizeof(fb_temp), "%.255s", fpath);
                }
            }
            closedir(sub);
            if (!g_tz_gpu[0] && dir_is_gpu && fb_temp[0]) {
                snprintf(g_tz_gpu, sizeof(g_tz_gpu), "%.255s", fb_temp);
            }
        }
        closedir(pd);
    }
}

static void emit_temp_kv(const char *key, const char *path) {
    if (!path || !path[0]) return;
    char buf[256];
    if (read_small_file(path, buf, sizeof(buf)) <= 0) return;
    long long v = 0;
    if (parse_temp_milli(buf, &v)) {
        printf("%s=%lld\n", key, v);
    } else {
        first_line(buf);
        if (buf[0]) printf("%s=%s\n", key, buf);
    }
}

static void probe_hardware(void) {
    if (g_probed) return;
    g_probed = 1;

    probe_cpu_count();
    probe_gpu();

    /* DDR devfreq (MTK dvfsrc, Qualcomm bus_dcvs/DDR & llcc/ddr, Exynos mif) */
    static const char *ddr_cands[] = {
        "/sys/devices/platform/soc/1c00f000.dvfsrc/mtk-dvfsrc-devfreq/devfreq/mtk-dvfsrc-devfreq",
        "/sys/class/devfreq/mtk-dvfsrc-devfreq",
        "/sys/devices/system/cpu/bus_dcvs/DDR",
        NULL
    };
    for (int i = 0; ddr_cands[i]; i++) {
        char cf_cand[384];
        snprintf(cf_cand, sizeof(cf_cand), "%.320s/cur_freq", ddr_cands[i]);
        if (file_readable(cf_cand) || dir_exists(ddr_cands[i])) {
            snprintf(g_ddr_dir, sizeof(g_ddr_dir), "%s", ddr_cands[i]);
            break;
        }
    }
    scan_devfreq_match("dvfsrc", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("ddr", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("llcc-ddr", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("llcc", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("mif", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("dmc", g_ddr_dir, sizeof(g_ddr_dir));
    scan_devfreq_match("dram", g_ddr_dir, sizeof(g_ddr_dir));

    /* Live MediaTek DVFSRC hardware DDR frequency dump (Dimensity 1c00f000 + Helio G85/G80/G90T/G95 10012000 + dynamic scan) */
    static const char *dump_cands[] = {
        "/sys/devices/platform/soc/1c00f000.dvfsrc/1c00f000.dvfsrc:dvfsrc-helper/dvfsrc_dump",
        "/sys/devices/platform/soc/1c00f000.dvfsrc/1c00f000.dvfsrc:dvfsrc-debug/dvfsrc_dump",
        "/sys/devices/platform/soc/1c00f000.dvfsrc/mtk-dvfsrc-helper/dvfsrc_dump",
        "/sys/devices/platform/1c00f000.dvfsrc/helio-dvfsrc/dvfsrc_dump",
        "/sys/devices/platform/10012000.dvfsrc/helio-dvfsrc/dvfsrc_dump",
        "/sys/devices/platform/soc/10012000.dvfsrc/helio-dvfsrc/dvfsrc_dump",
        "/sys/kernel/helio-dvfsrc/dvfsrc_dump",
        "/sys/kernel/debug/dvfsrc/dvfsrc_dump",
        NULL
    };
    for (int i = 0; dump_cands[i]; i++) {
        if (file_readable(dump_cands[i])) {
            snprintf(g_dvfsrc_dump, sizeof(g_dvfsrc_dump), "%s", dump_cands[i]);
            break;
        }
    }
    find_dvfsrc_dump_in("/sys/devices/platform/soc/1c00f000.dvfsrc");
    find_dvfsrc_dump_in("/sys/devices/platform/1c00f000.dvfsrc");
    find_dvfsrc_dump_in("/sys/devices/platform/10012000.dvfsrc");
    find_dvfsrc_dump_in("/sys/devices/platform/soc/10012000.dvfsrc");
    scan_platform_dvfsrc();

    /* UFS devfreq (MTK + Qualcomm + Exynos) */
    static const char *ufs_cands[] = {
        "/sys/devices/platform/soc/112b0000.ufshci/devfreq/112b0000.ufshci",
        "/sys/devices/platform/112b0000.ufshci/devfreq/112b0000.ufshci",
        "/sys/devices/platform/soc/11270000.ufshci/devfreq/11270000.ufshci",
        "/sys/class/devfreq/112b0000.ufshci",
        NULL
    };
    for (int i = 0; ufs_cands[i]; i++) {
        if (dir_exists(ufs_cands[i])) {
            snprintf(g_ufs_dir, sizeof(g_ufs_dir), "%s", ufs_cands[i]);
            break;
        }
    }
    scan_devfreq_match("ufshci", g_ufs_dir, sizeof(g_ufs_dir));
    scan_devfreq_match("ufshc", g_ufs_dir, sizeof(g_ufs_dir));
    scan_devfreq_match("ufs", g_ufs_dir, sizeof(g_ufs_dir));

    static const char *ufs_clk_cands[] = {
        "/sys/kernel/debug/clk/ufs_sel/clk_rate",
        "/sys/kernel/debug/clk/top_ufs_sel/clk_rate",
        "/sys/kernel/debug/clk/ufshci_clk/clk_rate",
        "/sys/kernel/debug/clk/ufs_clk/clk_rate",
        NULL
    };
    for (int i = 0; ufs_clk_cands[i]; i++) {
        if (file_readable(ufs_clk_cands[i])) {
            snprintf(g_ufs_clk, sizeof(g_ufs_clk), "%s", ufs_clk_cands[i]);
            break;
        }
    }

    /* Thermal zones (MTK + Qualcomm + Exynos + Tensor + Kirin + Rockchip/Amlogic) */
    {
        char cpu_fb[256] = "";
        scan_thermal_dir("/sys/class/thermal", cpu_fb, sizeof(cpu_fb));
        if (!g_tz_gpu[0] || !g_tz_cpu[0]) {
            scan_thermal_dir("/sys/devices/virtual/thermal", cpu_fb, sizeof(cpu_fb));
        }
        if (!g_tz_gpu[0] && file_has_valid_temp("/proc/mtktz/mtktsgpu")) {
            snprintf(g_tz_gpu, sizeof(g_tz_gpu), "/proc/mtktz/mtktsgpu");
        }
        if (!g_tz_gpu[0]) scan_hwmon_gpu_temp();
        if (!g_tz_gpu[0]) scan_tmu_gpu_temp();
        if (!g_tz_cpu[0] && file_has_valid_temp("/proc/mtktz/mtktscpu")) {
            snprintf(g_tz_cpu, sizeof(g_tz_cpu), "/proc/mtktz/mtktscpu");
        }
        if (!g_tz_cpu[0] && cpu_fb[0]) snprintf(g_tz_cpu, sizeof(g_tz_cpu), "%s", cpu_fb);
        if (!g_tz_soc[0] && g_tz_cpu[0]) snprintf(g_tz_soc, sizeof(g_tz_soc), "%s", g_tz_cpu);
    }
}

static void emit_kv_file(const char *key, const char *path) {
    if (!path || !path[0]) return;
    char buf[512];
    if (read_small_file(path, buf, sizeof(buf)) > 0) {
        first_line(buf);
        if (buf[0]) printf("%s=%s\n", key, buf);
    }
}

static unsigned long long read_live_ddr_from_dump(void) {
    if (!g_dvfsrc_dump[0]) return 0;
    char buf[4096];
    if (read_small_file(g_dvfsrc_dump, buf, sizeof(buf)) <= 0) return 0;
    unsigned long long fallback = 0;
    char *save = NULL;
    char *line = strtok_r(buf, "\n", &save);
    while (line) {
        char low[256];
        to_lower_copy(line, low, sizeof(low));
        char *t = low;
        while (*t == ' ' || *t == '\t') t++;
        int is_exact_ddr = (strncmp(t, "ddr", 3) == 0) &&
            (t[3] == ' ' || t[3] == '\t' || t[3] == ':' || t[3] == '=');
        if (is_exact_ddr ||
            ((strstr(low, "ddr") != NULL || strstr(low, "dram") != NULL) &&
             strstr(low, "opp") == NULL && strstr(low, "req") == NULL &&
             strstr(low, "qos") == NULL && strstr(low, "bw") == NULL &&
             strstr(low, "vcore") == NULL && strstr(low, "emi") == NULL &&
             strstr(low, "type") == NULL && strstr(low, "level") == NULL &&
             strstr(low, "force") == NULL && strstr(low, "cnt") == NULL)) {
            char *sep = strchr(line, ':');
            if (!sep) sep = strchr(line, '=');
            if (sep) {
                char *p = sep + 1;
                while (*p && !isdigit((unsigned char)*p)) p++;
                if (*p) {
                    unsigned long long val = strtoull(p, NULL, 10);
                    if (val >= 100ULL) {
                        if (is_exact_ddr) return val;
                        if (fallback == 0) fallback = val;
                    }
                }
            }
        }
        line = strtok_r(NULL, "\n", &save);
    }
    return fallback;
}

static void emit_live_gpufreqv2(void) {
    if (!g_gpufreq_st[0]) return;
    char buf[4096];
    if (read_small_file(g_gpufreq_st, buf, sizeof(buf)) <= 0) return;

    int power_on = -1;
    unsigned long long freq_khz = 0;

    char *save = NULL;
    char *line = strtok_r(buf, "\n", &save);
    while (line) {
        char low[256];
        to_lower_copy(line, low, sizeof(low));
        if (strstr(low, "power") != NULL && (strstr(low, "status") != NULL || strstr(low, "gpu-power") != NULL || strstr(low, "state") != NULL)) {
            if (strstr(low, "off") != NULL) power_on = 0;
            else if (strstr(low, "on") != NULL) power_on = 1;
        }
        if (strstr(low, "power_count") != NULL || strstr(low, "power count") != NULL) {
            char *colon = strchr(line, ':');
            if (colon) {
                char *p = colon + 1;
                while (*p && !isdigit((unsigned char)*p)) p++;
                if (*p && atoi(p) == 0) power_on = 0;
            }
        }
        if (freq_khz == 0 &&
            (strstr(low, "cur_fgpu") != NULL || strstr(low, "cur_fstack") != NULL ||
             strstr(low, "gpu-opp") != NULL || strstr(low, "stack-opp") != NULL ||
             strstr(low, "freq:") != NULL)) {
            char *fp = strstr(low, "freq");
            char *scan = fp ? (line + (fp - low)) : line;
            while (*scan && !isdigit((unsigned char)*scan)) scan++;
            if (*scan) {
                unsigned long long v = strtoull(scan, NULL, 10);
                if (v >= 100000ULL) freq_khz = v;
            }
        }
        line = strtok_r(NULL, "\n", &save);
    }
    if (power_on >= 0) printf("gpupwr=%d\n", power_on);
    if (freq_khz > 0) printf("gpufreqv2=%llu\n", freq_khz);
}

static void emit_live_gpufreq_v1(void) {
    if (!g_gpufreq_v1[0]) return;
    char buf[8192];
    if (read_small_file(g_gpufreq_v1, buf, sizeof(buf)) <= 0) return;

    unsigned long long freq_khz = 0;
    unsigned long long min_khz = g_v1_min_khz;
    unsigned long long max_khz = g_v1_max_khz;

    char *save = NULL;
    char *line = strtok_r(buf, "\n", &save);
    while (line) {
        char low[256];
        to_lower_copy(line, low, sizeof(low));

        /* Matches Kernel 4.14/4.19 Helio G85/G80/G90T/G95 (`g_cur_opp_freq = 950000`) & 3.18/4.4/4.9 (`g_cur_gpu_freq = 950000`) */
        if (freq_khz == 0 && (strstr(low, "g_cur_opp_freq") != NULL || strstr(low, "g_cur_gpu_freq") != NULL)) {
            char *k = strstr(low, "g_cur_opp_freq");
            if (!k) k = strstr(low, "g_cur_gpu_freq");
            char *p = line + (k - low);
            while (*p && !isdigit((unsigned char)*p)) p++;
            if (*p) {
                unsigned long long v = strtoull(p, NULL, 10);
                if (v >= 50000ULL && v <= 5000000ULL) freq_khz = v;
            }
        }
        if (max_khz == 0 && strstr(low, "max_freq") != NULL && strstr(low, "limited") == NULL) {
            char *p = strchr(line, '=');
            if (!p) p = strchr(line, ':');
            if (p) {
                while (*p && !isdigit((unsigned char)*p)) p++;
                if (*p) {
                    unsigned long long v = strtoull(p, NULL, 10);
                    if (v >= 50000ULL && v <= 5000000ULL) max_khz = v;
                }
            }
        }
        if (min_khz == 0 && strstr(low, "min_freq") != NULL && strstr(low, "limited") == NULL) {
            char *p = strchr(line, '=');
            if (!p) p = strchr(line, ':');
            if (p) {
                while (*p && !isdigit((unsigned char)*p)) p++;
                if (*p) {
                    unsigned long long v = strtoull(p, NULL, 10);
                    if (v >= 50000ULL && v <= 5000000ULL) min_khz = v;
                }
            }
        }
        line = strtok_r(NULL, "\n", &save);
    }

    if (freq_khz > 0) printf("gpufreqv1=%llu\n", freq_khz);
    if (!g_gpu_min[0] && min_khz > 0) printf("min=%llu\n", min_khz);
    if (!g_gpu_max[0] && max_khz > 0) printf("max=%llu\n", max_khz);
    if (!g_gpu_gov[0] && (freq_khz > 0 || g_gpufreq_opp[0])) puts("gov=mtk_gpufreq");
}


/* ---- Clean-room /dev/mali0 CSF hardware counter & clock fallback (non-root / ADB / Shizuku) ---- */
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

static int      g_mali_csf_init = 0; /* 0 = untried, 1 = active, -1 = unsupported */
static int      g_mali_fd       = -1;
static int      g_mali_rfd      = -1;
static uint8_t *g_mali_map      = NULL;
static uint32_t g_mali_buf_sz   = 0;
static double   g_mali_max_mhz  = 0.0;
static double   g_mali_last_mhz = 0.0;
static uint64_t g_mali_prev_ts  = 0;

static void mali_csf_close(void) {
    if (g_mali_map && g_mali_buf_sz > 0) {
        munmap(g_mali_map, (size_t)g_mali_buf_sz * MALI_RING_BUFS);
        g_mali_map = NULL;
    }
    if (g_mali_rfd >= 0) { close(g_mali_rfd); g_mali_rfd = -1; }
    if (g_mali_fd >= 0)  { close(g_mali_fd);  g_mali_fd  = -1; }
    g_mali_buf_sz = 0;
}

static uint64_t mali_csf_read_max_khz(int fd) {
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
        if ((key >> 2) == 6u) khz = val; /* KBASE_GPUPROP_GPU_FREQ_KHZ_MAX */
    }
    free(buf);
    return khz;
}

static int mali_csf_try_open(void) {
    if (g_mali_csf_init != 0) return g_mali_csf_init == 1;
    g_mali_csf_init = -1;

    g_mali_fd = open("/dev/mali0", O_RDWR | O_CLOEXEC);
    if (g_mali_fd < 0) return 0;

    /* Restrict strictly to CSF Mali GPUs (G310/G510/G610/G615/G710/G715/G720+) */
    MaliVerCheck vc = {1, 20};
    if (ioctl(g_mali_fd, MALI_IOCTL_VER_CSF, &vc) != 0) { mali_csf_close(); return 0; }

    MaliSetFlags sf = {0};
    if (ioctl(g_mali_fd, MALI_IOCTL_SET_FLAGS, &sf) != 0) { mali_csf_close(); return 0; }

    uint64_t max_khz = mali_csf_read_max_khz(g_mali_fd);
    if (max_khz < 50000ULL) { mali_csf_close(); return 0; }
    g_mali_max_mhz = (double)max_khz / 1000.0;

    MaliReaderSetup setup = {MALI_RING_BUFS, 0xffffffffu, 0, 0, 0};
    g_mali_rfd = ioctl(g_mali_fd, MALI_IOCTL_HWCNT, &setup);
    if (g_mali_rfd < 0) { mali_csf_close(); return 0; }

    uint32_t hwver = 0;
    if (ioctl(g_mali_rfd, MALI_RD_HWVER, &hwver) != 0 || hwver != 5u ||
        ioctl(g_mali_rfd, MALI_RD_BUFSIZE, &g_mali_buf_sz) != 0 || g_mali_buf_sz < 256u) {
        mali_csf_close();
        return 0;
    }

    void *m = mmap(NULL, (size_t)g_mali_buf_sz * MALI_RING_BUFS, PROT_READ, MAP_PRIVATE, g_mali_rfd, 0);
    if (m == MAP_FAILED) { mali_csf_close(); return 0; }
    g_mali_map = (uint8_t *)m;
    g_mali_csf_init = 1;
    return 1;
}

static int      g_mali_miss_cnt = 0;

static double mali_csf_pair_mhz(const MaliTimeInfo *x, const MaliTimeInfo *y, double max_mhz) {
    double dt_ns = (double)(y->out.sec - x->out.sec) * 1e9 + ((double)y->out.nsec - (double)x->out.nsec);
    if (dt_ns < 140000.0 || dt_ns > 550000.0 || y->out.cycles <= x->out.cycles) return -1.0;
    double mhz = ((double)(y->out.cycles - x->out.cycles) / dt_ns) * 1000.0;
    return (mhz >= 50.0 && mhz <= max_mhz * 1.05) ? mhz : -1.0;
}

static double mali_csf_sample_clock_mhz(int fd, double max_mhz) {
    double verified[6];
    int vcnt = 0;
    double unverified_best = -1.0;

    /* Contiguous back-to-back pair check (a -> 250us -> b -> 250us -> c):
     * If both halves agree within +-5%, the GPU was 100% continuously awake
     * across 500us (no power-gating inside either half). Taking the median of
     * verified pairs avoids both power-gate under-reads and 1-shot spike over-reads. */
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

        double m1 = mali_csf_pair_mhz(&a, &b, max_mhz);
        double m2 = mali_csf_pair_mhz(&b, &c, max_mhz);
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

static void emit_mali_csf_fallback(int need_cur, int need_max, int need_load) {
    if (!need_cur && !need_max && !need_load) return;
    if (!mali_csf_try_open()) return;

    int load_pct = -1;
    uint64_t active_cyc = 0;
    double interval_sec = 0.0;

    if (need_load || need_cur) {
        if (ioctl(g_mali_rfd, MALI_RD_DUMP, 0) == 0) {
            MaliRdMeta meta;
            memset(&meta, 0, sizeof(meta));
            if (ioctl(g_mali_rfd, MALI_RD_GET_BUF, &meta) == 0 && meta.buffer_idx < MALI_RING_BUFS) {
                const uint32_t *vals = (const uint32_t *)(g_mali_map + (size_t)meta.buffer_idx * g_mali_buf_sz);
                active_cyc = vals[4]; /* CSF FE GPU_ACTIVE */
                ioctl(g_mali_rfd, MALI_RD_PUT_BUF, &meta);

                if (g_mali_prev_ts != 0 && meta.timestamp > g_mali_prev_ts) {
                    interval_sec = (double)(meta.timestamp - g_mali_prev_ts) / 1e9;
                }
                g_mali_prev_ts = meta.timestamp;
            }
        }
    }

    double clk = (need_cur || need_load) ? mali_csf_sample_clock_mhz(g_mali_fd, g_mali_max_mhz) : -1.0;
    double floor_mhz = (interval_sec > 0.05 && active_cyc > 0) ? ((double)active_cyc / (interval_sec * 1e6)) : 0.0;
    if (floor_mhz > g_mali_max_mhz) floor_mhz = g_mali_max_mhz;

    if (clk > 0.0) {
        g_mali_last_mhz = (floor_mhz > clk) ? floor_mhz : clk;
        g_mali_miss_cnt = 0;
    } else if (active_cyc > 0) {
        g_mali_miss_cnt++;
        /* Hold at most 1 tick on a missed burst so clock drops don't linger */
        if (floor_mhz > g_mali_last_mhz) {
            g_mali_last_mhz = floor_mhz;
        } else if (g_mali_miss_cnt >= 2) {
            g_mali_last_mhz = (floor_mhz >= 50.0) ? floor_mhz : 0.0;
        }
    } else {
        g_mali_miss_cnt++;
        g_mali_last_mhz = 0.0;
    }

    if (need_load && interval_sec > 0.05) {
        double ref_mhz = (g_mali_last_mhz > 0.0) ? g_mali_last_mhz : g_mali_max_mhz;
        double pct = ((double)active_cyc / (ref_mhz * 1e6 * interval_sec)) * 100.0;
        if (pct < 0.0) pct = 0.0;
        if (pct > 100.0) pct = 100.0;
        load_pct = (int)(pct + 0.5);
    }

    if (need_cur && g_mali_last_mhz > 0.0) {
        printf("cur=%llu\n", (unsigned long long)(g_mali_last_mhz * 1000.0 + 0.5));
    }
    if (need_max && g_mali_max_mhz > 0.0) {
        printf("max=%llu\n", (unsigned long long)(g_mali_max_mhz * 1000.0 + 0.5));
    }
    if (need_load && load_pct >= 0) {
        printf("load=%d\n", load_pct);
    }
}

static void emit_live_pvr_status(void) {
    if (!g_pvr_status[0]) return;
    if (g_gpu_load[0] && g_gpu_cur[0]) return;
    char buf[4096];
    if (read_small_file(g_pvr_status, buf, sizeof(buf)) <= 0) return;

    int found_load = (g_gpu_load[0] != '\0');
    int found_cur = (g_gpu_cur[0] != '\0');

    char *save = NULL;
    char *line = strtok_r(buf, "\n", &save);
    while (line && (!found_load || !found_cur)) {
        char low[256];
        to_lower_copy(line, low, sizeof(low));
        if (!found_load && (strstr(low, "gpu utilisation") != NULL || strstr(low, "gpu utilization") != NULL)) {
            char *colon = strchr(line, ':');
            char *p = colon ? colon + 1 : line;
            while (*p && !isdigit((unsigned char)*p)) p++;
            if (*p) {
                unsigned long long pct = strtoull(p, NULL, 10);
                if (pct > 100ULL) pct = 100ULL;
                printf("load=%llu\n", pct);
                found_load = 1;
            }
        }
        if (!found_cur && (strstr(low, "gpu clock") != NULL || strstr(low, "clock speed") != NULL || strstr(low, "core clock") != NULL)) {
            char *colon = strchr(line, ':');
            char *p = colon ? colon + 1 : line;
            while (*p && !isdigit((unsigned char)*p)) p++;
            if (*p) {
                unsigned long long val = strtoull(p, NULL, 10);
                if (val >= 50ULL) {
                    printf("cur=%llu\n", val);
                    found_cur = 1;
                }
            }
        }
        line = strtok_r(NULL, "\n", &save);
    }
}

static void handle_init(void) {
    probe_hardware();
    printf("uid=%d\n", (int)getuid());
    printf("cpus=%d\n", g_cpu_count);
    printf("clusters=%s\n", g_clusters);
    printf("gpu_vendor=%s\n", g_gpu_vendor);
    printf("mali=%s\n", g_mali_dir);
    printf("gpu_cur=%s\n", g_gpu_cur);
    printf("gpu_cur_alt=%s\n", g_gpu_cur_alt);
    printf("gpuinfo=%s\n", g_gpu_info);
    printf("ddr=%s\n", g_ddr_dir);
    printf("dvfsrc_dump=%s\n", g_dvfsrc_dump);
    printf("ufs=%s\n", g_ufs_dir);
    printf("ufs_clk=%s\n", g_ufs_clk);
    printf("gpuload=%s\n", g_gpu_load[0] ? g_gpu_load : g_gpu_load_alt);
    printf("gpufreq_st=%s\n", g_gpufreq_st);
    printf("gpufreq_v1=%s\n", g_gpufreq_v1);
    printf("gpufreq_opp=%s\n", g_gpufreq_opp);
    printf("pvr_st=%s\n", g_pvr_status);
    printf("tz_cpu=%s\n", g_tz_cpu);
    printf("tz_gpu=%s\n", g_tz_gpu);
    printf("tz_ddr=%s\n", g_tz_ddr);
    printf("tz_soc=%s\n", g_tz_soc);
}

static unsigned long long read_proc_stat_total_only(void) {
    char buf[512];
    if (read_small_file("/proc/stat", buf, sizeof(buf)) <= 0) return 0;
    unsigned long long u=0, n=0, s=0, id=0, io=0, iq=0, si=0, st=0;
    if (sscanf(buf, "cpu %llu %llu %llu %llu %llu %llu %llu %llu",
               &u, &n, &s, &id, &io, &iq, &si, &st) >= 4) {
        return u + n + s + id + io + iq + si + st;
    }
    return 0;
}

static void handle_telem(void) {
    probe_hardware();
    char path[384];

    puts("@@MEM@@");
    FILE *fp = fopen("/proc/meminfo", "r");
    if (fp) {
        char line[256];
        int found = 0;
        while (fgets(line, sizeof(line), fp) && found < 6) {
            if (strncmp(line, "MemTotal:", 9) == 0 ||
                strncmp(line, "MemAvailable:", 13) == 0 ||
                strncmp(line, "SwapTotal:", 10) == 0 ||
                strncmp(line, "SwapFree:", 9) == 0 ||
                strncmp(line, "SwapCached:", 11) == 0 ||
                strncmp(line, "Dirty:", 6) == 0) {
                fputs(line, stdout);
                found++;
            }
        }
        fclose(fp);
    }

    puts("@@CPU@@");
    int core_pct[MAX_CPUS] = {0};
    int tot_pct = 0;
    int stat_ok = 0;
    fp = fopen("/proc/stat", "r");
    if (fp) {
        char line[256];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "cpu", 3) != 0) break;
            int idx = -1;
            if (line[3] == ' ') {
                idx = 0;
            } else if (isdigit((unsigned char)line[3])) {
                int cnum = atoi(line + 3);
                if (cnum >= 0 && cnum < MAX_CPUS) idx = cnum + 1;
            }
            if (idx < 0 || idx > MAX_CPUS) continue;
            unsigned long long u=0, n=0, s=0, id=0, io=0, iq=0, si=0, st=0;
            char tag[16];
            if (sscanf(line, "%15s %llu %llu %llu %llu %llu %llu %llu %llu",
                       tag, &u, &n, &s, &id, &io, &iq, &si, &st) >= 5) {
                stat_ok = 1;
                unsigned long long tot = u + n + s + id + io + iq + si + st;
                unsigned long long idle = id + io;
                int pct = 0;
                if (g_prev_tot[idx] > 0 && tot > g_prev_tot[idx]) {
                    unsigned long long dt = tot - g_prev_tot[idx];
                    unsigned long long di = (idle >= g_prev_idle[idx]) ? (idle - g_prev_idle[idx]) : 0;
                    if (dt > 0) {
                        unsigned long long busy = (dt > di) ? (dt - di) : 0;
                        pct = (int)((busy * 100ULL) / dt);
                        if (pct > 100) pct = 100;
                    }
                }
                g_prev_tot[idx] = tot;
                g_prev_idle[idx] = idle;
                if (idx == 0) tot_pct = pct; else core_pct[idx - 1] = pct;
            }
        }
        fclose(fp);
    }
    printf("stat_ok=%d\n", stat_ok);
    printf("count=%d\n", g_cpu_count);
    printf("total=%d\n", tot_pct);

    for (int i = 0; i < g_cpu_count; i++) {
        char on[16] = "1", cf[32] = "0", mn[32] = "0", mx[32] = "0";
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/online", i);
        if (read_small_file(path, on, sizeof(on)) > 0) first_line(on); else strcpy(on, "1");

        /* Fallback chain for Qualcomm / Exynos / MTK CPU clocks: scaling_cur_freq -> cpuinfo_cur_freq */
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", i);
        if (read_small_file(path, cf, sizeof(cf)) > 0) {
            first_line(cf);
        } else {
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_cur_freq", i);
            if (read_small_file(path, cf, sizeof(cf)) > 0) first_line(cf); else strcpy(cf, "0");
        }
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_min_freq", i);
        if (read_small_file(path, mn, sizeof(mn)) > 0) {
            first_line(mn);
        } else {
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_min_freq", i);
            if (read_small_file(path, mn, sizeof(mn)) > 0) first_line(mn); else strcpy(mn, "0");
        }
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_max_freq", i);
        if (read_small_file(path, mx, sizeof(mx)) > 0) {
            first_line(mx);
        } else {
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
            if (read_small_file(path, mx, sizeof(mx)) > 0) first_line(mx); else strcpy(mx, "0");
        }
        printf("c%d=%s %s %s %s %d\n", i, on, cf, mn, mx, core_pct[i]);
    }

    puts("@@GPU@@");
    printf("vendor=%s\n", g_gpu_vendor);
    {
        char cbuf[256] = "";
        unsigned long long cval = 0;
        if (g_gpu_cur[0] && read_small_file(g_gpu_cur, cbuf, sizeof(cbuf)) > 0) {
            first_line(cbuf);
            cval = parse_first_freq_val(cbuf);
        }
        if (cval == 0 && g_gpu_cur_alt[0] && read_small_file(g_gpu_cur_alt, cbuf, sizeof(cbuf)) > 0) {
            first_line(cbuf);
            cval = parse_first_freq_val(cbuf);
        }
        if (cval == 0 && g_gpufreq_opp_freq[0] && read_small_file(g_gpufreq_opp_freq, cbuf, sizeof(cbuf)) > 0) {
            first_line(cbuf);
            unsigned long long oppv = parse_first_freq_val(cbuf);
            if (oppv >= 50000ULL) cval = oppv;
        }
        if (cval > 0) printf("cur=%llu\n", cval);
    }
    emit_kv_file("min", g_gpu_min);
    emit_kv_file("max", g_gpu_max);
    emit_kv_file("gov", g_gpu_gov);
    if (g_gpu_load[0]) {
        emit_kv_file("load", g_gpu_load);
    } else if (g_gpu_load_alt[0]) {
        /* Qualcomm KGSL gpubusy format: "<busy_us> <total_us>" */
        char gb[128];
        if (read_small_file(g_gpu_load_alt, gb, sizeof(gb)) > 0) {
            unsigned long long busy = 0, total = 0;
            if (sscanf(gb, "%llu %llu", &busy, &total) == 2 && total > 0) {
                unsigned long long pct = (busy * 100ULL) / total;
                if (pct > 100ULL) pct = 100ULL;
                printf("load=%llu\n", pct);
            }
        }
    }
    emit_live_gpufreqv2();
    emit_live_gpufreq_v1();
    emit_live_pvr_status();
    emit_mali_csf_fallback(
        !g_gpu_cur[0] && !g_gpufreq_st[0] && !g_gpufreq_v1[0],
        !g_gpu_max[0] && !g_gpufreq_v1[0],
        !g_gpu_load[0] && !g_gpu_load_alt[0]
    );
    emit_kv_file("pp", "/sys/class/misc/mali0/device/power_policy");

    puts("@@SUBSYS@@");
    unsigned long long ddr_live = read_live_ddr_from_dump();
    if (ddr_live > 0) printf("ddr_live=%llu\n", ddr_live);
    if (g_ddr_dir[0]) { snprintf(path, sizeof(path), "%s/cur_freq", g_ddr_dir); emit_kv_file("ddr", path); }
    if (g_ufs_clk[0]) emit_kv_file("ufs_live", g_ufs_clk);
    if (g_ufs_dir[0]) {
        snprintf(path, sizeof(path), "%s/cur_freq", g_ufs_dir); emit_kv_file("ufs", path);
        snprintf(path, sizeof(path), "%s/target_freq", g_ufs_dir); emit_kv_file("ufs_target", path);
    }

    puts("@@BAT@@");
    emit_kv_file("cap", "/sys/class/power_supply/battery/capacity");
    emit_kv_file("volt", "/sys/class/power_supply/battery/voltage_now");
    if (file_readable("/sys/class/power_supply/battery/current_now")) {
        emit_kv_file("bc", "/sys/class/power_supply/battery/current_now");
    } else if (file_readable("/sys/class/power_supply/google_battery/current_now")) {
        emit_kv_file("bc", "/sys/class/power_supply/google_battery/current_now");
    } else if (file_readable("/sys/class/power_supply/max1720x_battery/current_now")) {
        emit_kv_file("bc", "/sys/class/power_supply/max1720x_battery/current_now");
    }
    emit_kv_file("bm", "/sys/class/power_supply/bms/current_now");
    emit_kv_file("temp", "/sys/class/power_supply/battery/temp");
    emit_kv_file("cyc", "/sys/class/power_supply/battery/cycle_count");
    emit_kv_file("cyc2", "/sys/class/power_supply/bms/cycle_count");
    emit_kv_file("up", "/proc/uptime");
    printf("w=%d\n", file_writable("/sys/class/power_supply/battery/constant_charge_current") ? 1 : 0);
    emit_kv_file("n", "/sys/class/power_supply/battery/constant_charge_current");
    emit_kv_file("st", "/sys/class/power_supply/battery/status");
    emit_kv_file("usb_on", "/sys/class/power_supply/usb/online");
    emit_kv_file("up_usb", "/sys/class/power_supply/usb/present");
    emit_kv_file("ac_on", "/sys/class/power_supply/ac/online");
    emit_kv_file("ui", "/sys/class/power_supply/usb/input_current_now");
    emit_kv_file("uv", "/sys/class/power_supply/usb/voltage_now");
    emit_kv_file("cc", "/sys/class/power_supply/battery/charge_counter");
    if (file_readable("/sys/class/power_supply/bms/charge_now")) emit_kv_file("cc_bms", "/sys/class/power_supply/bms/charge_now");
    else emit_kv_file("cc_bms", "/sys/class/power_supply/battery/charge_now");
    if (file_readable("/sys/class/power_supply/bms/charge_full")) emit_kv_file("cf", "/sys/class/power_supply/bms/charge_full");
    else emit_kv_file("cf", "/sys/class/power_supply/battery/charge_full");
    if (file_readable("/sys/class/power_supply/bms/charge_full_design")) emit_kv_file("cfd", "/sys/class/power_supply/bms/charge_full_design");
    else emit_kv_file("cfd", "/sys/class/power_supply/battery/charge_full_design");
    if (file_readable("/sys/class/power_supply/bms/capacity_raw")) emit_kv_file("cap_raw", "/sys/class/power_supply/bms/capacity_raw");
    else emit_kv_file("cap_raw", "/sys/class/power_supply/battery/capacity_raw");
    if (file_readable("/sys/class/power_supply/bms/soc_decimal")) emit_kv_file("soc_dec", "/sys/class/power_supply/bms/soc_decimal");
    else emit_kv_file("soc_dec", "/sys/class/power_supply/battery/soc_decimal");
    printf("isw=%d\n", file_writable("/sys/class/power_supply/battery/input_suspend") ? 1 : 0);
    emit_kv_file("isv", "/sys/class/power_supply/battery/input_suspend");
    emit_kv_file("save", "/data/local/tmp/bypass_normal");

    puts("@@MNT@@");
    int st_mnt = 0, cur_mnt = 0;
    fp = fopen("/proc/1/mountinfo", "r");
    if (fp) {
        char line[512];
        while (fgets(line, sizeof(line), fp)) {
            if (strstr(line, " - tmpfs ")) {
                if (strstr(line, "/battery/status ")) st_mnt = 1;
                if (strstr(line, "/battery/current_now ")) cur_mnt = 1;
            }
        }
        fclose(fp);
    }
    printf("st_mnt=%d\ncur_mnt=%d\n", st_mnt, cur_mnt);

    puts("@@THERM@@");
    emit_temp_kv("cpu", g_tz_cpu);
    emit_temp_kv("gpu", g_tz_gpu);
    emit_temp_kv("ddr", g_tz_ddr);
    emit_temp_kv("soc", g_tz_soc);
}

typedef struct {
    int pid;
    int rss_mb;
    float cpu_pct;
    char name[128];
} ProcOut;

static int cmp_proc_out(const void *a, const void *b) {
    const ProcOut *pa = (const ProcOut *)a;
    const ProcOut *pb = (const ProcOut *)b;
    if (pb->cpu_pct > pa->cpu_pct + 0.05f) return 1;
    if (pa->cpu_pct > pb->cpu_pct + 0.05f) return -1;
    return pb->rss_mb - pa->rss_mb;
}

static unsigned long long find_prev_tick(const PidTick *arr, int cnt, int id, int *found) {
    for (int i = 0; i < cnt; i++) {
        if (arr[i].pid == id) { *found = 1; return arr[i].ticks; }
    }
    *found = 0;
    return 0;
}

static void handle_procs(int limit) {
    if (limit <= 0 || limit > MAX_PROCS) limit = 160;
    unsigned long long cur_tot = read_proc_stat_total_only();
    unsigned long long dt = (cur_tot > g_prev_proc_cpu_tot) ? (cur_tot - g_prev_proc_cpu_tot) : 1ULL;
    long page_kb = sysconf(_SC_PAGESIZE) / 1024;
    if (page_kb <= 0) page_kb = 4;

    DIR *d = opendir("/proc");
    if (!d) return;

    static PidTick next_ticks[MAX_PROCS];
    static ProcOut out_list[MAX_PROCS];
    int next_cnt = 0;
    int out_cnt = 0;
    double scale_pct = (double)(g_cpu_count > 0 ? g_cpu_count : 8) * 100.0;

    struct dirent *de;
    char path[128], buf[512], cmd[256];
    while ((de = readdir(d)) != NULL && out_cnt < MAX_PROCS) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        int pid = atoi(de->d_name);
        if (pid <= 0) continue;

        snprintf(path, sizeof(path), "/proc/%d/stat", pid);
        if (read_small_file(path, buf, sizeof(buf)) <= 0) continue;

        char *lp = strchr(buf, '(');
        char *rp = strrchr(buf, ')');
        if (!lp || !rp || rp <= lp) continue;

        char comm[64];
        size_t clen = (size_t)(rp - lp - 1);
        if (clen >= sizeof(comm)) clen = sizeof(comm) - 1;
        memcpy(comm, lp + 1, clen);
        comm[clen] = '\0';

        char *p = rp + 2;
        unsigned long long utime = 0, stime = 0;
        long rss_pages = 0;
        int field = 1;
        while (*p) {
            while (*p == ' ') p++;
            if (!*p) break;
            if (field == 12) utime = strtoull(p, &p, 10);
            else if (field == 13) stime = strtoull(p, &p, 10);
            else if (field == 22) { rss_pages = strtol(p, &p, 10); break; }
            else { while (*p && *p != ' ') p++; }
            field++;
        }

        unsigned long long ticks = utime + stime;
        if (next_cnt < MAX_PROCS) {
            next_ticks[next_cnt].pid = pid;
            next_ticks[next_cnt].ticks = ticks;
            next_cnt++;
        }

        float cpu_pct = 0.0f;
        if (g_prev_proc_cpu_tot > 0) {
            int found = 0;
            unsigned long long prev = find_prev_tick(g_prev_procs, g_prev_proc_cnt, pid, &found);
            if (found && ticks >= prev) {
                cpu_pct = (float)((ticks - prev) * scale_pct / (double)dt);
                if (cpu_pct > (float)scale_pct) cpu_pct = (float)scale_pct;
            }
        }

        snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
        int cn = read_small_file(path, cmd, sizeof(cmd));
        const char *name_src = comm;
        if (cn > 0 && cmd[0] != '\0') {
            cmd[sizeof(cmd) - 1] = '\0';
            name_src = cmd;
        }

        ProcOut *o = &out_list[out_cnt++];
        o->pid = pid;
        o->rss_mb = (int)((rss_pages * page_kb) / 1024L);
        o->cpu_pct = cpu_pct;
        snprintf(o->name, sizeof(o->name), "%.127s", name_src);
        for (char *c = o->name; *c; c++) {
            if (*c == '|' || *c == '\n' || *c == '\r') *c = ' ';
        }
    }
    closedir(d);

    g_prev_proc_cpu_tot = cur_tot;
    g_prev_proc_cnt = next_cnt;
    memcpy(g_prev_procs, next_ticks, (size_t)next_cnt * sizeof(PidTick));

    qsort(out_list, (size_t)out_cnt, sizeof(ProcOut), cmp_proc_out);
    int n = (out_cnt < limit) ? out_cnt : limit;
    for (int i = 0; i < n; i++) {
        printf("%d|%d|%.1f|%s\n", out_list[i].pid, out_list[i].rss_mb, out_list[i].cpu_pct, out_list[i].name);
    }
}

static void handle_pidof(const char *pkg) {
    if (!pkg || !pkg[0]) return;
    DIR *d = opendir("/proc");
    if (!d) return;
    struct dirent *de;
    char path[128], cmd[256];
    while ((de = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        snprintf(path, sizeof(path), "/proc/%.32s/cmdline", de->d_name);
        if (read_small_file(path, cmd, sizeof(cmd)) > 0) {
            if (strcmp(cmd, pkg) == 0) {
                puts(de->d_name);
                break;
            }
        }
    }
    closedir(d);
}

static char g_last_th_pkg[160] = "";

static void scan_pid_tasks(
    int pid,
    int has_prev,
    unsigned long long dt,
    double scale_pct,
    PidTick *next_th,
    int *next_cnt,
    ProcOut *out_list,
    int *out_cnt
) {
    char tdir[64];
    snprintf(tdir, sizeof(tdir), "/proc/%d/task", pid);
    DIR *d = opendir(tdir);
    if (!d) return;

    struct dirent *de;
    char path[128], buf[512];
    while ((de = readdir(d)) != NULL && *out_cnt < MAX_THREADS) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        int tid = atoi(de->d_name);
        snprintf(path, sizeof(path), "/proc/%d/task/%d/stat", pid, tid);
        if (read_small_file(path, buf, sizeof(buf)) <= 0) continue;

        char *lp = strchr(buf, '(');
        char *rp = strrchr(buf, ')');
        if (!lp || !rp || rp <= lp) continue;
        char tname[64];
        size_t clen = (size_t)(rp - lp - 1);
        if (clen >= sizeof(tname)) clen = sizeof(tname) - 1;
        memcpy(tname, lp + 1, clen);
        tname[clen] = '\0';
        for (char *c = tname; *c; c++) {
            if (*c == '|' || *c == '\n' || *c == '\r' || *c == ';' || *c == ':') *c = '_';
        }

        char *p = rp + 2;
        unsigned long long utime = 0, stime = 0;
        int field = 1;
        while (*p) {
            while (*p == ' ') p++;
            if (!*p) break;
            if (field == 12) utime = strtoull(p, &p, 10);
            else if (field == 13) { stime = strtoull(p, &p, 10); break; }
            else { while (*p && *p != ' ') p++; }
            field++;
        }
        unsigned long long ticks = utime + stime;
        if (*next_cnt < MAX_THREADS) {
            next_th[*next_cnt].pid = tid;
            next_th[*next_cnt].ticks = ticks;
            (*next_cnt)++;
        }
        float cpu_pct = 0.0f;
        if (has_prev) {
            int found = 0;
            unsigned long long prev = find_prev_tick(g_prev_th, g_prev_th_cnt, tid, &found);
            if (found && ticks >= prev) {
                cpu_pct = (float)((ticks - prev) * scale_pct / (double)dt);
                if (cpu_pct > 100.0f) cpu_pct = 100.0f;
            }
        }
        ProcOut *o = &out_list[(*out_cnt)++];
        o->pid = tid;
        o->rss_mb = 0;
        o->cpu_pct = cpu_pct;
        snprintf(o->name, sizeof(o->name), "%s", tname);
    }
    closedir(d);
}

static void handle_threads(int pid, int limit) {
    if (pid <= 0) return;
    if (limit <= 0 || limit > 48) limit = 6;
    unsigned long long cur_tot = read_proc_stat_total_only();
    double scale_pct = (double)(g_cpu_count > 0 ? g_cpu_count : 8) * 100.0;

    static PidTick next_th[MAX_THREADS];
    static ProcOut out_list[MAX_THREADS];
    int next_cnt = 0, out_cnt = 0;
    int same_pid = (pid == g_last_th_pid && g_prev_th_cpu_tot > 0);
    unsigned long long dt = (cur_tot > g_prev_th_cpu_tot) ? (cur_tot - g_prev_th_cpu_tot) : 1ULL;

    scan_pid_tasks(pid, same_pid, dt, scale_pct, next_th, &next_cnt, out_list, &out_cnt);

    g_last_th_pid = pid;
    g_last_th_pkg[0] = '\0';
    g_prev_th_cpu_tot = cur_tot;
    g_prev_th_cnt = next_cnt;
    memcpy(g_prev_th, next_th, (size_t)next_cnt * sizeof(PidTick));

    qsort(out_list, (size_t)out_cnt, sizeof(ProcOut), cmp_proc_out);
    int n = (out_cnt < limit) ? out_cnt : limit;
    for (int i = 0; i < n; i++) {
        printf("%d|%.1f|%s\n", out_list[i].pid, out_list[i].cpu_pct, out_list[i].name);
    }
}

static void handle_threads_pkg(const char *pkg, int limit) {
    if (!pkg || !pkg[0]) return;
    if (limit <= 0 || limit > 48) limit = 16;
    size_t plen = strlen(pkg);

    DIR *d = opendir("/proc");
    if (!d) return;

    int pids[32];
    int pid_cnt = 0;
    uid_t app_uid = 0;
    struct dirent *de;
    char path[128], cmd[256];

    while ((de = readdir(d)) != NULL && pid_cnt < 32) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        int pid = atoi(de->d_name);
        if (pid <= 0) continue;
        snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
        if (read_small_file(path, cmd, sizeof(cmd)) > 0) {
            if (strncmp(cmd, pkg, plen) == 0 && (cmd[plen] == '\0' || cmd[plen] == ':')) {
                pids[pid_cnt++] = pid;
                if (app_uid == 0) {
                    struct stat st;
                    snprintf(path, sizeof(path), "/proc/%d", pid);
                    if (stat(path, &st) == 0 && st.st_uid >= 10000) app_uid = st.st_uid;
                }
            }
        }
    }
    if (app_uid >= 10000 && pid_cnt < 32) {
        rewinddir(d);
        while ((de = readdir(d)) != NULL && pid_cnt < 32) {
            if (!isdigit((unsigned char)de->d_name[0])) continue;
            int pid = atoi(de->d_name);
            if (pid <= 0) continue;
            int dup = 0;
            for (int k = 0; k < pid_cnt; k++) if (pids[k] == pid) { dup = 1; break; }
            if (dup) continue;
            struct stat st;
            snprintf(path, sizeof(path), "/proc/%d", pid);
            if (stat(path, &st) == 0 && st.st_uid == app_uid) {
                pids[pid_cnt++] = pid;
            }
        }
    }
    closedir(d);

    if (pid_cnt == 0) return;

    unsigned long long cur_tot = read_proc_stat_total_only();
    double scale_pct = (double)(g_cpu_count > 0 ? g_cpu_count : 8) * 100.0;
    static PidTick next_th[MAX_THREADS];
    static ProcOut out_list[MAX_THREADS];
    int next_cnt = 0, out_cnt = 0;
    int same_pkg = (strcmp(pkg, g_last_th_pkg) == 0 && g_prev_th_cpu_tot > 0);
    unsigned long long dt = (cur_tot > g_prev_th_cpu_tot) ? (cur_tot - g_prev_th_cpu_tot) : 1ULL;

    for (int i = 0; i < pid_cnt; i++) {
        scan_pid_tasks(pids[i], same_pkg, dt, scale_pct, next_th, &next_cnt, out_list, &out_cnt);
    }

    g_last_th_pid = -1;
    snprintf(g_last_th_pkg, sizeof(g_last_th_pkg), "%.159s", pkg);
    g_prev_th_cpu_tot = cur_tot;
    g_prev_th_cnt = next_cnt;
    memcpy(g_prev_th, next_th, (size_t)next_cnt * sizeof(PidTick));

    qsort(out_list, (size_t)out_cnt, sizeof(ProcOut), cmp_proc_out);
    int n = (out_cnt < limit) ? out_cnt : limit;
    for (int i = 0; i < n; i++) {
        printf("%d|%.1f|%s\n", out_list[i].pid, out_list[i].cpu_pct, out_list[i].name);
    }
}

static void handle_read(const char *path) {
    char buf[8192];
    int n = read_small_file(path, buf, sizeof(buf));
    if (n > 0) {
        fwrite(buf, 1, (size_t)n, stdout);
        if (buf[n - 1] != '\n') fputc('\n', stdout);
    }
}

static void handle_write(const char *path, const char *val) {
    chmod(path, 0644);
    int fd = open(path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        printf("ERR:%d\n", errno);
        return;
    }
    char wbuf[512];
    int len = snprintf(wbuf, sizeof(wbuf), "%s\n", val);
    ssize_t wr = write(fd, wbuf, (size_t)len);
    int saved_err = errno;
    close(fd);
    if (wr < 0) printf("ERR:%d\n", saved_err);
    else puts("OK");
}

static void handle_exec_shell(const char *cmd) {
    if (!cmd || !cmd[0]) return;
    size_t clen = strlen(cmd);
    char *wrapped = (char *)malloc(clen + 16);
    if (!wrapped) return;
    snprintf(wrapped, clen + 16, "(%s) 2>&1", cmd);
    FILE *fp = popen(wrapped, "r");
    free(wrapped);
    if (!fp) return;
    char buf[4096];
    size_t n;
    int last_nl = 1;
    while ((n = fread(buf, 1, sizeof(buf), fp)) > 0) {
        fwrite(buf, 1, n, stdout);
        last_nl = (buf[n - 1] == '\n');
    }
    if (!last_nl) fputc('\n', stdout);
    pclose(fp);
}

static int dispatch_line(char *line) {
    trim_inplace(line);
    if (!line[0]) return 0;
    if (strcmp(line, "QUIT") == 0) {
        puts("@@END@@");
        fflush(stdout);
        return 1;
    } else if (strcmp(line, "STOP_SERVER") == 0) {
        puts("OK");
        puts("@@END@@");
        fflush(stdout);
        return 2;
    } else if (strcmp(line, "INIT") == 0) {
        handle_init();
    } else if (strcmp(line, "TELEM") == 0) {
        handle_telem();
    } else if (strncmp(line, "PROCS", 5) == 0) {
        int lim = 160;
        sscanf(line + 5, "%d", &lim);
        handle_procs(lim);
    } else if (strncmp(line, "PIDOF ", 6) == 0) {
        handle_pidof(line + 6);
    } else if (strncmp(line, "THREADS_PKG ", 12) == 0) {
        char pkg_buf[160] = "";
        int lim = 16;
        if (sscanf(line + 12, "%159s %d", pkg_buf, &lim) >= 1) {
            handle_threads_pkg(pkg_buf, lim);
        }
    } else if (strncmp(line, "THREADS ", 8) == 0) {
        int pid = 0, lim = 6;
        sscanf(line + 8, "%d %d", &pid, &lim);
        handle_threads(pid, lim);
    } else if (strncmp(line, "READ ", 5) == 0) {
        handle_read(line + 5);
    } else if (strncmp(line, "WRITE ", 6) == 0) {
        char *p = line + 6;
        char *sp = strchr(p, ' ');
        if (sp) {
            *sp = '\0';
            handle_write(p, sp + 1);
        } else {
            puts("ERR:ARGS");
        }
    } else if (strncmp(line, "EXEC ", 5) == 0) {
        handle_exec_shell(line + 5);
    }
    puts("@@END@@");
    fflush(stdout);
    return 0;
}

/* Loopback-only authenticated ADB shell server (127.0.0.1:<port>) for non-root USB/Wireless ADB activation */
static int run_adb_tcp_server(int port, const char *token, const char *port_file) {
    signal(SIGPIPE, SIG_IGN);
    int srv = socket(AF_INET, SOCK_STREAM, 0);
    if (srv < 0) return 1;
    int opt = 1;
    setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

    struct sockaddr_in addr;
    int bound_port = -1;
    for (int off = 0; off < 10; off++) {
        int cand = port + off;
        if (cand > 65535) break;
        memset(&addr, 0, sizeof(addr));
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = htons((uint16_t)cand);
        if (bind(srv, (struct sockaddr *)&addr, sizeof(addr)) == 0) {
            bound_port = cand;
            break;
        }
    }
    if (bound_port < 0) {
        close(srv);
        return 2;
    }
    if (port_file && port_file[0]) {
        FILE *pf = fopen(port_file, "w");
        if (pf) {
            fprintf(pf, "%d\n", bound_port);
            fclose(pf);
            chmod(port_file, 0644);
        }
    }
    if (listen(srv, 8) < 0) {
        close(srv);
        return 3;
    }

    int orig_stdout = dup(STDOUT_FILENO);
    int stop_all = 0;
    char line[4096];

    while (!stop_all) {
        int cli = accept(srv, NULL, NULL);
        if (cli < 0) {
            if (errno == EINTR) continue;
            break;
        }
        struct timeval tv;
        tv.tv_sec = 8;
        tv.tv_usec = 0;
        setsockopt(cli, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        setsockopt(cli, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

        int rfd = dup(cli);
        if (rfd < 0) { close(cli); continue; }
        FILE *in = fdopen(rfd, "r");
        if (!in) { close(rfd); close(cli); continue; }

        if (fgets(line, sizeof(line), in)) {
            trim_inplace(line);
            if (strncmp(line, "AUTH ", 5) == 0 && strcmp(line + 5, token) == 0) {
                fflush(stdout);
                dup2(cli, STDOUT_FILENO);
                setvbuf(stdout, NULL, _IOFBF, 16384);
                while (fgets(line, sizeof(line), in)) {
                    int rc = dispatch_line(line);
                    if (rc == 1) break;
                    if (rc == 2) { stop_all = 1; break; }
                }
                fflush(stdout);
                if (orig_stdout >= 0) dup2(orig_stdout, STDOUT_FILENO);
            }
        }
        fclose(in);
        close(cli);
    }

    if (orig_stdout >= 0) close(orig_stdout);
    close(srv);
    return 0;
}

int main(int argc, char **argv) {
    if (argc >= 4 && strcmp(argv[1], "--adb-server") == 0) {
        int port = atoi(argv[2]);
        if (port < 1024 || port > 65535 || !argv[3][0]) return 1;
        const char *pfile = (argc >= 5) ? argv[4] : NULL;
        return run_adb_tcp_server(port, argv[3], pfile);
    }
    setvbuf(stdout, NULL, _IOFBF, 16384);
    char line[4096];
    while (fgets(line, sizeof(line), stdin)) {
        if (dispatch_line(line) != 0) break;
    }
    return 0;
}
