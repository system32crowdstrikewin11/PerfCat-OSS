(() => {
  "use strict";

  const PALETTE = {
    bg: "#0A0B0F",
    card: "#16181F",
    border: "#252936",
    pill: "#1F2330",
    grid: "#2A2F3D",
    text: "#F3F4F6",
    muted: "#9CA3AF",
    sky: "#38BDF8",
    green: "#22C55E",
    orange: "#F97316",
    tempOrange: "#EA580C",
    white: "#E5E7EB",
    barBlue: "#60A5FA",
    purple: "#A855F7",
    cyan: "#22D3EE",
    lightBlue: "#93C5FD",
    deepBlue: "#2563EB",
    iceBlue: "#7DD3FC",
    compareGhost: "#FACC15"
  };

  const state = {
    sessions: [],
    activeId: null,
    compareId: "",
    hoverIndex: -1,
    hoverFrac: -1,
    hoverChartId: null,
    chartHighlights: {},
    chartEntries: []
  };

  const $ = (id) => document.getElementById(id);

  // ---- Robust RFC-4180 CSV line parser ----
  function parseCsvRow(line) {
    const out = [];
    let cur = "";
    let inQuotes = false;
    for (let i = 0; i < line.length; i++) {
      const ch = line[i];
      if (inQuotes) {
        if (ch === '"' && line[i + 1] === '"') {
          cur += '"';
          i++;
        } else if (ch === '"') {
          inQuotes = false;
        } else {
          cur += ch;
        }
      } else {
        if (ch === '"') {
          inQuotes = true;
        } else if (ch === ",") {
          out.push(cur.trim());
          cur = "";
        } else {
          cur += ch;
        }
      }
    }
    out.push(cur.trim());
    return out;
  }

  function toNum(v, fallback = 0) {
    const n = Number(v);
    return Number.isFinite(n) ? n : fallback;
  }

  function formatDuration(ms) {
    const sec = Math.max(0, Math.round(ms / 1000));
    if (sec >= 60) return `${Math.floor(sec / 60)}m ${sec % 60}s`;
    return `${sec}s`;
  }

  function fmtTick(v) {
    if (Math.abs(v) >= 100 || Math.abs(v - Math.round(v)) < 0.05) return String(Math.round(v));
    return v.toFixed(1);
  }

  function computeMetrics(session) {
    const samples = session.samples || [];
    if (!samples.length && session.presetMetrics) {
      return session.presetMetrics;
    }
    const validFps = samples.map((x) => x.fps).filter((x) => x > 0.5);
    const avgFps = validFps.length ? validFps.reduce((a, b) => a + b, 0) / validFps.length : 0;
    const maxFps = validFps.length ? Math.max(...validFps) : 0;
    const minFps = validFps.length ? Math.min(...validFps) : 0;
    let varianceFps = 0;
    if (validFps.length >= 2) {
      const sq = validFps.reduce((acc, v) => acc + (v - avgFps) ** 2, 0) / validFps.length;
      varianceFps = Math.sqrt(sq);
    }
    const sortedFps = [...validFps].sort((a, b) => a - b);
    const cnt5 = Math.max(1, Math.floor(sortedFps.length * 0.05));
    const low5 = sortedFps.length ? sortedFps.slice(0, cnt5).reduce((a, b) => a + b, 0) / cnt5 : 0;

    // Exact RecordedSession.pointOnePercentLowFps formula
    const allFt = [];
    for (const s of samples) {
      for (const ft of s.frameTimeSpikes || []) {
        if (ft >= 2 && ft <= 2500) allFt.push(ft);
      }
    }
    let low01 = 0;
    if (allFt.length >= 20) {
      allFt.sort((a, b) => b - a);
      const cnt = Math.max(1, Math.ceil(allFt.length * 0.001));
      const avgWorst = allFt.slice(0, cnt).reduce((a, b) => a + b, 0) / cnt;
      if (avgWorst > 0.5) {
        const ftFps = 1000 / avgWorst;
        low01 = Math.min(avgFps > 0.5 ? avgFps : ftFps, Math.max(0.1, ftFps));
      }
    } else if (sortedFps.length) {
      const cnt = Math.max(1, Math.ceil(sortedFps.length * 0.001));
      low01 = sortedFps.slice(0, cnt).reduce((a, b) => a + b, 0) / cnt;
    }

    const smooth45 = validFps.length ? (validFps.filter((v) => v >= 45).length * 100) / validFps.length : 0;
    const maxTempC = samples.length ? Math.max(...samples.map((x) => x.batTempC)) : 0;
    const avgPowerW = samples.length ? samples.reduce((a, b) => a + Math.abs(b.powerW), 0) / samples.length : 0;
    const durationMs = samples.length ? samples[samples.length - 1].elapsedMs : (session.durationMs || 0);

    return {
      durationMs,
      avgFps,
      maxFps,
      minFps,
      varianceFps,
      fivePercentLowFps: low5,
      pointOnePercentLowFps: low01,
      smoothnessGe45Pct: smooth45,
      maxTempC,
      avgPowerW
    };
  }

  // ---- Parse PerfCat Detailed CSV, Summary CSV, Detailed JSON & Raw Session JSON ----
  function parseInputFile(fileName, text) {
    const trimmed = text.trim();
    if (!trimmed) throw new Error("File is empty");

    if (trimmed.startsWith("{")) {
      return [parsePerfCatJson(fileName, JSON.parse(trimmed))];
    }

    const rawLines = trimmed.split(/\r?\n/).filter((l) => l.trim().length > 0);
    const meta = {};
    let headerIdx = 0;

    if (rawLines[0].startsWith("#")) {
      const comment = rawLines[0].slice(1).trim();
      for (const pair of comment.split(",")) {
        const eq = pair.indexOf("=");
        if (eq > 0) {
          meta[pair.slice(0, eq).trim()] = pair.slice(eq + 1).trim();
        }
      }
      headerIdx = 1;
    }

    if (headerIdx >= rawLines.length) throw new Error("No CSV header found");
    const headers = parseCsvRow(rawLines[headerIdx]).map((h) => h.toLowerCase());
    const colIdx = Object.fromEntries(headers.map((h, i) => [h, i]));

    // Case 1: PerfCat Summary CSV (app_name, package_name, avg_fps, ...)
    if ("app_name" in colIdx && "avg_fps" in colIdx && !("sample_index" in colIdx)) {
      const parsed = [];
      for (let r = headerIdx + 1; r < rawLines.length; r++) {
        const row = parseCsvRow(rawLines[r]);
        if (row.length < 5) continue;
        const g = (k, d = "") => (k in colIdx && row[colIdx[k]] !== undefined ? row[colIdx[k]] : d);
        const appLabel = g("app_name", fileName);
        const pkg = g("package_name", "unknown.app");
        const durSec = toNum(g("duration_sec", 0));
        parsed.push({
          id: `sum_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`,
          sourceKind: "Summary CSV",
          fileName,
          appLabel,
          packageName: pkg,
          startedAtText: g("started_at", "—"),
          platform: g("platform", "—"),
          model: g("model", "—"),
          sdkInt: g("sdk_int", "—"),
          graphicsApi: g("graphics_api", "Unknown"),
          renderResolution: g("render_resolution", "N/A"),
          note: g("note", ""),
          sampleCountOverride: toNum(g("sample_count", 0)),
          samples: [],
          presetMetrics: {
            durationMs: durSec * 1000,
            avgFps: toNum(g("avg_fps")),
            maxFps: toNum(g("max_fps")),
            minFps: toNum(g("min_fps")),
            varianceFps: toNum(g("fps_variance")),
            smoothnessGe45Pct: toNum(g("smoothness_ge45_pct")),
            fivePercentLowFps: toNum(g("low_5pct_fps")),
            pointOnePercentLowFps: toNum(g("low_0_1pct_fps")),
            maxTempC: toNum(g("max_bat_temp_c")),
            avgPowerW: toNum(g("avg_power_w"))
          },
          summaryExtras: {
            "Max Frame Time": `${toNum(g("max_frametime_ms")).toFixed(2)} ms`,
            "Avg CPU Load": `${toNum(g("avg_cpu_pct")).toFixed(1)}%`,
            ...(toNum(g("max_cpu_c0_mhz")) > 0 ? {
              "Peak Cluster Clocks": toNum(g("max_cpu_c2_mhz")) > 0
                ? `C0 ${g("max_cpu_c0_mhz")} · C1 ${g("max_cpu_c1_mhz")} · C2 ${g("max_cpu_c2_mhz")} MHz`
                : `C0 ${g("max_cpu_c0_mhz")} · C1 ${g("max_cpu_c1_mhz")} MHz`
            } : {}),
            "Avg / Max CPU Temp": `${toNum(g("avg_cpu_temp_c")).toFixed(1)}°C / ${toNum(g("max_cpu_temp_c")).toFixed(1)}°C`,
            "Avg / Max Bat Temp": `${toNum(g("avg_bat_temp_c")).toFixed(1)}°C / ${toNum(g("max_bat_temp_c")).toFixed(1)}°C`,
            "Avg / Max GPU Freq": `${g("avg_gpu_mhz", "0")} / ${g("max_gpu_mhz", "0")} MHz`,
            "Avg GPU Load": `${toNum(g("avg_gpu_pct")).toFixed(1)}%`,
            "Avg / Max DDR": `${g("avg_ddr_mhz", "0")} / ${g("max_ddr_mhz", "0")} MHz`,
            "Avg / Max Power": `${toNum(g("avg_power_w")).toFixed(2)}W / ${toNum(g("max_power_w")).toFixed(2)}W`,
            "Battery Drain": `${g("battery_start_pct", "0")}% → ${g("battery_end_pct", "0")}%`
          }
        });
      }
      if (!parsed.length) throw new Error("Summary CSV had no data rows");
      return parsed;
    }

    // Case 2: PerfCat Detailed CSV
    if (!("fps" in colIdx)) {
      throw new Error("Unrecognized CSV format (missing fps column)");
    }

    const samples = [];
    for (let r = headerIdx + 1; r < rawLines.length; r++) {
      const row = parseCsvRow(rawLines[r]);
      if (row.length < 4) continue;
      const g = (k, d = 0) => (k in colIdx ? row[colIdx[k]] : d);
      const ftRaw = String(g("frametime_samples_ms", "") || "");
      const spikes = ftRaw
        ? ftRaw.split(";").map((x) => toNum(x, -1)).filter((x) => x > 0)
        : [];
      const elapsedMs = "elapsed_ms" in colIdx
        ? toNum(g("elapsed_ms"))
        : Math.round(toNum(g("elapsed_sec")) * 1000);
      const thRaw = String(g("threads", "") || "");
      const threads = thRaw
        ? thRaw.split(";").map((item) => {
            const parts = item.split(":");
            if (parts.length < 3) return null;
            const tid = Math.round(toNum(parts[0], 0));
            const pct = toNum(parts[parts.length - 1], 0);
            const name = parts.slice(1, parts.length - 1).join(":").trim();
            return (tid > 0 && name) ? { tid, name, cpuPercent: pct } : null;
          }).filter(Boolean)
        : [];

      samples.push({
        elapsedMs,
        fps: toNum(g("fps")),
        maxFrameTimeMs: toNum(g("max_frametime_ms")),
        frameTimeSpikes: spikes,
        cpuTotalPct: Math.round(toNum(g("cpu_total_pct"))),
        cpuC0Pct: Math.round(toNum(g("cpu_c0_pct"))),
        cpuC1Pct: Math.round(toNum(g("cpu_c1_pct"))),
        cpuC2Pct: Math.round(toNum(g("cpu_c2_pct"))),
        cpuC0Mhz: Math.round(toNum(g("cpu_c0_mhz"))),
        cpuC1Mhz: Math.round(toNum(g("cpu_c1_mhz"))),
        cpuC2Mhz: Math.round(toNum(g("cpu_c2_mhz"))),
        cpuTempC: toNum(g("cpu_temp_c")),
        batTempC: toNum(g("bat_temp_c")),
        gpuMhz: Math.round(toNum(g("gpu_mhz"))),
        gpuPct: Math.round(toNum(g("gpu_pct"))),
        ddrMhz: Math.round(toNum(g("ddr_mhz"))),
        powerW: toNum(g("power_w")),
        batteryPct: Math.round(toNum(g("battery_pct"))),
        threads
      });
    }

    if (!samples.length) throw new Error("Detailed CSV contained 0 valid samples");

    const stampMatch = fileName.match(/(\d{8})_(\d{6})/);
    const startedAtText = stampMatch
      ? `${stampMatch[1].slice(0, 4)}-${stampMatch[1].slice(4, 6)}-${stampMatch[1].slice(6, 8)} ${stampMatch[2].slice(0, 2)}:${stampMatch[2].slice(2, 4)}:${stampMatch[2].slice(4, 6)}`
      : fileName;

    return [{
      id: `csv_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`,
      sourceKind: "Detailed CSV",
      fileName,
      appLabel: meta.app || fileName.replace(/^PerfCat_/, "").replace(/_detailed\.csv$/i, ""),
      packageName: meta.package || "unknown.app",
      startedAtText,
      platform: meta.platform || "—",
      model: meta.model || "—",
      sdkInt: meta.sdk || "—",
      graphicsApi: meta.api || "Unknown",
      renderResolution: meta.render_res || "N/A",
      maxCpuMhz: Math.round(toNum(meta.max_cpu_cap_mhz, 0)),
      maxGpuMhz: Math.round(toNum(meta.max_gpu_cap_mhz, 0)),
      maxDdrMhz: Math.round(toNum(meta.max_ddr_cap_mhz, 0)),
      note: meta.note || "",
      samples
    }];
  }

  function parsePerfCatJson(fileName, obj) {
    const rawSamples = Array.isArray(obj.samples) ? obj.samples : [];
    const samples = rawSamples.map((x) => ({
      elapsedMs: toNum(x.elapsedMs ?? x.t),
      fps: toNum(x.fps),
      maxFrameTimeMs: toNum(x.maxFrameTimeMs ?? x.mft),
      frameTimeSpikes: Array.isArray(x.frameTimeSpikesMs ?? x.ft)
        ? (x.frameTimeSpikesMs ?? x.ft).map((v) => toNum(v))
        : [],
      cpuTotalPct: Math.round(toNum(x.cpuTotalPct ?? x.ct)),
      cpuC0Pct: Math.round(toNum(x.cpuC0Pct ?? x.c0p)),
      cpuC1Pct: Math.round(toNum(x.cpuC1Pct ?? x.c1p)),
      cpuC2Pct: Math.round(toNum(x.cpuC2Pct ?? x.c2p)),
      cpuC0Mhz: Math.round(toNum(x.cpuC0Mhz ?? x.c0m)),
      cpuC1Mhz: Math.round(toNum(x.cpuC1Mhz ?? x.c1m)),
      cpuC2Mhz: Math.round(toNum(x.cpuC2Mhz ?? x.c2m)),
      cpuTempC: toNum(x.cpuTempC ?? x.tc),
      batTempC: toNum(x.batTempC ?? x.tb),
      gpuMhz: Math.round(toNum(x.gpuMhz ?? x.gm)),
      gpuPct: Math.round(toNum(x.gpuPct ?? x.gp)),
      ddrMhz: Math.round(toNum(x.ddrMhz ?? x.ddr)),
      powerW: toNum(x.powerW ?? x.pw),
      batteryPct: Math.round(toNum(x.batteryPct ?? x.bp)),
      threads: Array.isArray(x.threads ?? x.th)
        ? (x.threads ?? x.th).map((t) => ({
            tid: Math.round(toNum(t.tid, 0)),
            name: String(t.name ?? t.n ?? "").trim(),
            cpuPercent: toNum(t.cpuPercent ?? t.p, 0)
          })).filter((t) => t.tid > 0 && t.name)
        : []
    }));

    const startedMs = toNum(obj.startedAtMs, 0);
    const startedAtText = startedMs
      ? new Date(startedMs).toISOString().replace("T", " ").slice(0, 19)
      : fileName;

    return {
      id: `json_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`,
      sourceKind: "Detailed JSON",
      fileName,
      appLabel: obj.appLabel || fileName,
      packageName: obj.packageName || "unknown.app",
      startedAtText,
      platform: obj.platform || "—",
      model: obj.model || "—",
      sdkInt: obj.sdkInt ? `SDK(${obj.sdkInt})` : "—",
      graphicsApi: obj.graphicsApi || "Unknown",
      renderResolution: obj.renderResolution || "N/A",
      maxCpuMhz: Math.round(toNum(obj.maxCpuMhz, 0)),
      maxGpuMhz: Math.round(toNum(obj.maxGpuMhz, 0)),
      maxDdrMhz: Math.round(toNum(obj.maxDdrMhz, 0)),
      note: obj.note || "",
      samples
    };
  }

  // ---- Build exact 8 PerfCat charts (matching SessionDetailScreen.kt & ReportImageExporter.kt) ----
  function buildChartSpecs(session, compareSession) {
    const s = session.samples;
    if (!s.length) return [];

    const peakFps = Math.max(...s.map((x) => x.fps), 1);
    const cmpPeakFps = compareSession?.samples?.length
      ? Math.max(...compareSession.samples.map((x) => x.fps), 1)
      : 0;
    const fpsCap = Math.max(60, Math.ceil(Math.max(peakFps, cmpPeakFps) / 10) * 10);
    const tempMax = Math.max(50, Math.ceil((Math.max(...s.map((x) => x.batTempC)) + 2) / 5) * 5);

    const fpsSeries = [
      { name: "FPS", values: s.map((x) => x.fps), color: PALETTE.white },
      { name: "Temp °C", values: s.map((x) => x.batTempC), color: PALETTE.tempOrange, useRightAxis: true }
    ];
    let fpsLegend = "■ FPS (White)   ■ Temp °C (Orange)";
    if (compareSession?.samples?.length) {
      fpsSeries.push({
        name: "Compare FPS",
        values: compareSession.samples.map((x) => x.fps),
        color: PALETTE.compareGhost,
        dashed: true
      });
      fpsLegend += `   ┄ ${compareSession.appLabel} FPS (Yellow)`;
    }

    const spikes = [];
    for (const x of s) {
      if (x.frameTimeSpikes && x.frameTimeSpikes.length) {
        for (const ft of x.frameTimeSpikes) spikes.push(ft);
      } else {
        spikes.push(x.maxFrameTimeMs);
      }
    }
    const ftVisible = spikes.slice(-220);
    const maxFt = spikes.length ? Math.max(...spikes) : 0;

    const peakC0 = Math.max(...s.map((x) => x.cpuC0Mhz), 0);
    const peakC1 = Math.max(...s.map((x) => x.cpuC1Mhz), 0);
    const peakC2 = Math.max(...s.map((x) => x.cpuC2Mhz), 0);
    const hasC2 = s.some((x) => x.cpuC2Mhz > 0 || x.cpuC2Pct > 0);
    const peakCpu = Math.max(peakC0, peakC1, peakC2);
    const advCpu = toNum(session.maxCpuMhz, 0);
    const cpuCap = advCpu > 0
      ? Math.max(advCpu, peakCpu)
      : Math.max(1000, Math.ceil(peakCpu / 200) * 200);
    const clusterPeaksStr = hasC2
      ? `PEAK C0 ${peakC0} · C1 ${peakC1} · C2 ${peakC2} MHz`
      : `PEAK C0 ${peakC0} · C1 ${peakC1} MHz`;

    const gFreqs = s.map((x) => x.gpuMhz);
    const gPcts = s.map((x) => x.gpuPct);
    const peakGpu = Math.max(...gFreqs, 0);
    const avgGpu = Math.round(gFreqs.reduce((a, b) => a + b, 0) / gFreqs.length);
    const avgGpuLoad = Math.round(gPcts.reduce((a, b) => a + b, 0) / gPcts.length);
    const advGpu = toNum(session.maxGpuMhz, 0);
    const gpuCap = advGpu > 0
      ? Math.max(advGpu, peakGpu)
      : Math.max(500, Math.ceil(peakGpu / 100) * 100);

    const dFreqs = s.map((x) => x.ddrMhz);
    const peakDdr = Math.max(...dFreqs, 0);
    const avgDdr = Math.round(dFreqs.reduce((a, b) => a + b, 0) / dFreqs.length);
    const advDdr = toNum(session.maxDdrMhz, 0);
    const ddrCap = advDdr > 0
      ? Math.max(advDdr, peakDdr)
      : Math.max(1600, Math.ceil(peakDdr / 400) * 400);

    const absP = s.map((x) => Math.abs(x.powerW));
    const maxP = Math.max(...absP, 0);
    const minP = Math.min(...absP);
    const avgP = absP.reduce((a, b) => a + b, 0) / absP.length;

    const ct = s.map((x) => x.cpuTempC);
    const maxCt = Math.max(...ct, 0);
    const minCt = Math.min(...ct);
    const avgCt = ct.reduce((a, b) => a + b, 0) / ct.length;

    return [
      {
        id: "fps",
        title: "FPS & Temperature (°C)",
        legend: fpsLegend,
        series: fpsSeries,
        leftRange: [0, fpsCap],
        rightRange: [20, tempMax]
      },
      {
        id: "ft",
        title: "Frame Time (ms)",
        legend: `MAX: ${maxFt.toFixed(2)} ms`,
        series: [{ name: "Frame Time", values: ftVisible, color: PALETTE.barBlue, asBars: true }],
        leftRange: [0, Math.max(50, Math.min(160, maxFt))],
        rightRange: null
      },
      {
        id: "cpu_pct",
        title: "CPU Usage (%)",
        legend: "■ C0 (Purple)   ■ C1 (Cyan)   ■ C2 (Orange)",
        series: [
          { name: "Cluster 0", values: s.map((x) => x.cpuC0Pct), color: PALETTE.purple },
          { name: "Cluster 1", values: s.map((x) => x.cpuC1Pct), color: PALETTE.cyan },
          { name: "Cluster 2", values: s.map((x) => x.cpuC2Pct), color: PALETTE.orange }
        ],
        leftRange: [0, 100],
        rightRange: null
      },
      {
        id: "cpu_mhz",
        title: "CPU Frequency (MHz)",
        legend: `■ C0  ■ C1${hasC2 ? "  ■ C2" : ""}  ·  ${clusterPeaksStr}${advCpu > 0 ? ` / CAP ${advCpu}` : ""}`,
        series: [
          { name: `C0 (${peakC0}MHz)`, values: s.map((x) => x.cpuC0Mhz), color: PALETTE.purple },
          { name: `C1 (${peakC1}MHz)`, values: s.map((x) => x.cpuC1Mhz), color: PALETTE.cyan },
          ...(hasC2 ? [{ name: `C2 (${peakC2}MHz)`, values: s.map((x) => x.cpuC2Mhz), color: PALETTE.orange }] : [])
        ],
        leftRange: [0, cpuCap],
        rightRange: null
      },
      {
        id: "gpu",
        title: "GPU Frequency (MHz) & Usage (%)",
        legend: `■ Freq MAX ${peakGpu} / AVG ${avgGpu} MHz${advGpu > 0 ? ` (CAP ${advGpu})` : ""}   ■ Load AVG ${avgGpuLoad}%`,
        series: [
          { name: "GPU Freq", values: gFreqs, color: PALETTE.lightBlue },
          { name: "GPU Load", values: gPcts, color: PALETTE.deepBlue, useRightAxis: true }
        ],
        leftRange: [0, gpuCap],
        rightRange: [0, 100]
      },
      {
        id: "ddr",
        title: "DDR (MHz)",
        legend: `■ DDR   MAX ${peakDdr} MHz · AVG ${avgDdr} MHz`,
        series: [{ name: "DDR Freq", values: dFreqs, color: PALETTE.iceBlue }],
        leftRange: [0, ddrCap],
        rightRange: null
      },
      {
        id: "pwr",
        title: "Power (W) & Capacity (%)",
        legend: `MAX: ${maxP.toFixed(2)}W   MIN: ${minP.toFixed(2)}W   AVG: ${avgP.toFixed(2)}W`,
        series: [
          { name: "Power (W)", values: absP, color: PALETTE.lightBlue },
          { name: "Battery %", values: s.map((x) => x.batteryPct), color: PALETTE.deepBlue, useRightAxis: true }
        ],
        leftRange: [0, Math.max(10, Math.ceil(maxP + 2))],
        rightRange: [0, 100]
      },
      {
        id: "ctemp",
        title: "CPU Temperature (°C)",
        legend: `MAX: ${maxCt.toFixed(1)}°C   MIN: ${minCt.toFixed(1)}°C   AVG: ${avgCt.toFixed(1)}°C`,
        series: [{ name: "CPU Temp", values: ct, color: PALETTE.iceBlue }],
        leftRange: [0, Math.max(100, Math.ceil(maxCt + 10))],
        rightRange: null
      }
    ];
  }

  function drawChart(canvas, spec, durationMs, hoverFrac, highlightedIndex = null) {
    const dpr = window.devicePixelRatio || 1;
    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(240, Math.round(rect.width));
    const cssH = Math.max(160, Math.round(rect.height));
    if (canvas.width !== Math.round(cssW * dpr) || canvas.height !== Math.round(cssH * dpr)) {
      canvas.width = Math.round(cssW * dpr);
      canvas.height = Math.round(cssH * dpr);
    }

    const ctx = canvas.getContext("2d");
    ctx.save();
    ctx.scale(dpr, dpr);
    ctx.clearRect(0, 0, cssW, cssH);

    const hasRight = spec.rightRange !== null;
    const activeIdx = (typeof highlightedIndex === "number" && highlightedIndex >= 0 && highlightedIndex < spec.series.length)
      ? highlightedIndex
      : null;
    const activeSr = activeIdx !== null ? spec.series[activeIdx] : null;

    const padL = 42;
    const padR = hasRight ? 38 : 12;
    const padT = 10;
    const padB = 22;
    const cw = Math.max(10, cssW - padL - padR);
    const ch = Math.max(10, cssH - padT - padB);

    const [lMin, lMaxRaw] = spec.leftRange;
    const lMax = Math.max(lMaxRaw, lMin + 1);
    const [rMin, rMaxRaw] = spec.rightRange || [0, 100];
    const rMax = Math.max(rMaxRaw, rMin + 1);

    ctx.font = "10.5px ui-monospace, Menlo, Consolas, monospace";
    ctx.strokeStyle = PALETTE.grid;
    ctx.lineWidth = 1;

    const leftActive = !activeSr || !activeSr.useRightAxis || !hasRight;
    const rightActive = !activeSr || activeSr.useRightAxis;

    // 5 dashed horizontal grid lines + left/right ticks
    for (let i = 0; i <= 4; i++) {
      const frac = i / 4;
      const y = padT + ch * (1 - frac);
      ctx.save();
      ctx.setLineDash([4, 4]);
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(padL + cw, y);
      ctx.stroke();
      ctx.restore();

      ctx.save();
      ctx.textAlign = "right";
      ctx.fillStyle = activeSr ? (leftActive ? activeSr.color : PALETTE.muted) : PALETTE.muted;
      ctx.globalAlpha = leftActive ? 1 : 0.28;
      ctx.fillText(fmtTick(lMin + (lMax - lMin) * frac), padL - 6, y + 3.5);
      ctx.restore();

      if (hasRight) {
        ctx.save();
        ctx.textAlign = "left";
        ctx.fillStyle = activeSr ? (rightActive ? activeSr.color : PALETTE.muted) : PALETTE.muted;
        ctx.globalAlpha = rightActive ? 1 : 0.28;
        ctx.fillText(fmtTick(rMin + (rMax - rMin) * frac), padL + cw + 6, y + 3.5);
        ctx.restore();
      }
    }

    // X-axis time ticks
    ctx.fillStyle = PALETTE.muted;
    ctx.textAlign = "center";
    const durSec = Math.max(1, durationMs / 1000);
    for (let i = 0; i <= 4; i++) {
      const frac = i / 4;
      const x = padL + cw * frac;
      const sec = Math.round(durSec * frac);
      const lbl = sec >= 60 ? `${Math.floor(sec / 60)}m${sec % 60}s` : `${sec}s`;
      ctx.fillText(lbl, x, cssH - 5);
    }

    // Draw dimmed series first, then highlighted series on top
    const order = activeIdx !== null
      ? spec.series.map((_, idx) => idx).filter((idx) => idx !== activeIdx).concat([activeIdx])
      : spec.series.map((_, idx) => idx);

    for (const idx of order) {
      const sr = spec.series[idx];
      const vals = sr.values;
      if (!vals || !vals.length) continue;
      const isHighlighted = activeIdx === idx;
      const isDimmed = activeIdx !== null && activeIdx !== idx;
      const minV = sr.useRightAxis && hasRight ? rMin : lMin;
      const maxV = sr.useRightAxis && hasRight ? rMax : lMax;
      const span = Math.max(0.001, maxV - minV);

      ctx.save();
      ctx.globalAlpha = isDimmed ? 0.14 : 1.0;

      if (sr.asBars) {
        ctx.fillStyle = sr.color;
        const step = cw / Math.max(1, vals.length);
        const bw = Math.max(1.5, step * 0.65);
        for (let i = 0; i < vals.length; i++) {
          const norm = Math.max(0, Math.min(1, (vals[i] - minV) / span));
          const x = padL + i * step;
          const topY = padT + ch * (1 - norm);
          ctx.fillRect(x, topY, bw, padT + ch - topY);
        }
      } else {
        ctx.strokeStyle = sr.color;
        ctx.lineWidth = isHighlighted ? 2.8 : (isDimmed ? 1.2 : 2.0);
        ctx.lineCap = "round";
        ctx.lineJoin = "round";
        if (sr.dashed) ctx.setLineDash([5, 4]);
        ctx.beginPath();
        const denom = Math.max(1, vals.length - 1);
        for (let i = 0; i < vals.length; i++) {
          const norm = Math.max(0, Math.min(1, (vals[i] - minV) / span));
          const x = padL + (i / denom) * cw;
          const y = padT + ch * (1 - norm);
          if (i === 0) ctx.moveTo(x, y);
          else ctx.lineTo(x, y);
        }
        ctx.stroke();
      }

      // Highlighted series dashed average guide line
      if (isHighlighted) {
        const avgV = vals.reduce((a, b) => a + b, 0) / vals.length;
        const avgNorm = Math.max(0, Math.min(1, (avgV - minV) / span));
        const avgY = padT + ch * (1 - avgNorm);
        ctx.globalAlpha = 0.55;
        ctx.strokeStyle = sr.color;
        ctx.lineWidth = 1.2;
        ctx.setLineDash([4, 4]);
        ctx.beginPath();
        ctx.moveTo(padL, avgY);
        ctx.lineTo(padL + cw, avgY);
        ctx.stroke();
      }
      ctx.restore();
    }

    // Active-chart vertical hover hairline + point marker(s)
    if (hoverFrac >= 0 && hoverFrac <= 1) {
      const hx = padL + hoverFrac * cw;
      ctx.save();
      ctx.strokeStyle = "rgba(56, 189, 248, 0.78)";
      ctx.lineWidth = 1.3;
      ctx.setLineDash([3, 3]);
      ctx.beginPath();
      ctx.moveTo(hx, padT);
      ctx.lineTo(hx, padT + ch);
      ctx.stroke();
      ctx.restore();

      for (const idx of order) {
        const sr = spec.series[idx];
        const vals = sr.values;
        if (!vals || !vals.length || sr.asBars) continue;
        const isDimmed = activeIdx !== null && activeIdx !== idx;
        if (isDimmed) continue;
        const vIdx = Math.round(hoverFrac * Math.max(0, vals.length - 1));
        const val = vals[vIdx];
        const minV = sr.useRightAxis && hasRight ? rMin : lMin;
        const maxV = sr.useRightAxis && hasRight ? rMax : lMax;
        const span = Math.max(0.001, maxV - minV);
        const norm = Math.max(0, Math.min(1, (val - minV) / span));
        const py = padT + ch * (1 - norm);
        ctx.save();
        ctx.fillStyle = sr.color;
        ctx.beginPath();
        ctx.arc(hx, py, activeIdx === idx ? 4.2 : 3.2, 0, Math.PI * 2);
        ctx.fill();
        ctx.strokeStyle = PALETTE.card;
        ctx.lineWidth = 1.5;
        ctx.stroke();
        ctx.restore();
      }
    }

    ctx.restore();
    return { padL, cw };
  }

  function redrawAllCharts() {
    const active = getActiveSession();
    if (!active || !active.samples.length) return;
    const metrics = computeMetrics(active);
    for (const entry of state.chartEntries) {
      const hi = entry.spec.id in state.chartHighlights ? state.chartHighlights[entry.spec.id] : null;
      const chartFrac = (entry.spec.id === state.hoverChartId && state.hoverFrac >= 0)
        ? state.hoverFrac
        : -1;
      entry.geom = drawChart(entry.canvas, entry.spec, metrics.durationMs, chartFrac, hi);
    }
    updateScrubStrip(active);
  }

  function formatSeriesVal(chartId, srName, val) {
    if (chartId === "fps") return /temp/i.test(srName) ? `${val.toFixed(1)}°C` : `${val.toFixed(1)} FPS`;
    if (chartId === "ft") return `${val.toFixed(2)} ms`;
    if (chartId === "cpu_pct") return `${Math.round(val)}%`;
    if (chartId === "cpu_mhz" || chartId === "ddr") return `${Math.round(val)} MHz`;
    if (chartId === "gpu") return /load/i.test(srName) ? `${Math.round(val)}%` : `${Math.round(val)} MHz`;
    if (chartId === "pwr") return /battery/i.test(srName) ? `${Math.round(val)}%` : `${val.toFixed(2)}W`;
    if (chartId === "ctemp") return `${val.toFixed(1)}°C`;
    return val.toFixed(1);
  }

  function updateScrubStrip(session) {
    const strip = $("scrubStrip");
    if (!session.samples.length) {
      strip.classList.add("hidden");
      return;
    }
    strip.classList.remove("hidden");
    const activeEntry = state.hoverChartId
      ? state.chartEntries.find((e) => e.spec.id === state.hoverChartId)
      : null;
    const idx = state.hoverIndex;
    if (!activeEntry || state.hoverFrac < 0 || idx < 0 || idx >= session.samples.length) {
      $("scrubTime").textContent = "Touch or hover any chart to inspect samples";
      $("scrubHint").textContent = "Inspects one chart at a time";
      $("scrubValues").innerHTML = "";
      return;
    }
    const x = session.samples[idx];
    const tSec = (x.elapsedMs / 1000).toFixed(1);
    const spec = activeEntry.spec;
    const hi = spec.id in state.chartHighlights ? state.chartHighlights[spec.id] : null;
    $("scrubTime").textContent = `${spec.title} · #${idx + 1} (t=${tSec}s)`;
    $("scrubHint").textContent = "Active chart only";
    $("scrubValues").innerHTML = spec.series.map((sr, sIdx) => {
      const vals = sr.values || [];
      if (!vals.length) return "";
      const vIdx = Math.round(state.hoverFrac * Math.max(0, vals.length - 1));
      const v = vals[vIdx];
      const dimStyle = (hi !== null && hi !== sIdx) ? "opacity:0.38;" : "";
      return `<span style="color:${sr.color};${dimStyle}">${escapeHtml(sr.name)} <b>${formatSeriesVal(spec.id, sr.name, v)}</b></span>`;
    }).join("");
  }

  function getActiveSession() {
    return state.sessions.find((s) => s.id === state.activeId) || state.sessions[0] || null;
  }

  function getCompareSession() {
    if (!state.compareId) return null;
    return state.sessions.find((s) => s.id === state.compareId && s.id !== state.activeId) || null;
  }

  function renderUI() {
    const active = getActiveSession();
    const hasSessions = state.sessions.length > 0;
    $("dropZone").classList.toggle("compact", hasSessions);
    $("sessionBar").classList.toggle("hidden", !hasSessions);
    $("reportRoot").classList.toggle("hidden", !active);
    $("btnExportPng").disabled = !active;

    if (!active) return;

    // Session Tabs
    const tabsEl = $("sessionTabs");
    tabsEl.innerHTML = "";
    for (const s of state.sessions) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "session-tab" + (s.id === active.id ? " active" : "");
      const m = computeMetrics(s);
      btn.innerHTML = `<span>${escapeHtml(s.appLabel)} <span class="muted">(${m.avgFps.toFixed(1)} FPS)</span></span>`;
      const xBtn = document.createElement("span");
      xBtn.className = "tab-close";
      xBtn.textContent = "×";
      xBtn.title = "Remove session";
      xBtn.addEventListener("click", (ev) => {
        ev.stopPropagation();
        state.sessions = state.sessions.filter((item) => item.id !== s.id);
        if (state.activeId === s.id) state.activeId = state.sessions[0]?.id || null;
        if (state.compareId === s.id) state.compareId = "";
        state.hoverIndex = -1;
        state.hoverFrac = -1;
        state.hoverChartId = null;
        state.chartHighlights = {};
        renderUI();
      });
      btn.appendChild(xBtn);
      btn.addEventListener("click", () => {
        state.activeId = s.id;
        if (state.compareId === s.id) state.compareId = "";
        state.hoverIndex = -1;
        state.hoverFrac = -1;
        state.hoverChartId = null;
        state.chartHighlights = {};
        renderUI();
      });
      tabsEl.appendChild(btn);
    }

    // Compare Dropdown
    const cmpSel = $("compareSelect");
    const prevVal = state.compareId;
    cmpSel.innerHTML = `<option value="">None</option>`;
    for (const s of state.sessions) {
      if (s.id === active.id) continue;
      const opt = document.createElement("option");
      opt.value = s.id;
      opt.textContent = `${s.appLabel} (${s.fileName})`;
      if (s.id === prevVal) opt.selected = true;
      cmpSel.appendChild(opt);
    }
    if (!state.sessions.some((s) => s.id === state.compareId && s.id !== active.id)) {
      state.compareId = "";
    }

    const metrics = computeMetrics(active);
    const cmp = getCompareSession();

    // Meta Card
    $("metaAppLabel").textContent = active.appLabel;
    $("metaSourceBadge").textContent = active.sourceKind;
    $("metaPackage").textContent = active.packageName;
    $("metaPlatform").textContent = active.platform;
    $("metaModel").textContent = active.model;
    $("metaSdk").textContent = String(active.sdkInt).startsWith("SDK") || active.sdkInt === "—"
      ? active.sdkInt
      : `SDK(${active.sdkInt})`;
    $("metaSamples").textContent = String(active.samples.length || active.sampleCountOverride || 0);

    const apiEl = $("metaApi");
    const apiTxt = active.graphicsApi || "Unknown";
    apiEl.textContent = apiTxt;
    apiEl.style.color = /vulkan/i.test(apiTxt)
      ? PALETTE.orange
      : /opengl/i.test(apiTxt)
        ? PALETTE.sky
        : PALETTE.muted;

    const vpEl = $("metaViewport");
    const vpTxt = active.renderResolution || "N/A";
    vpEl.textContent = vpTxt;
    vpEl.style.color = vpTxt !== "N/A" && vpTxt !== "Unknown" ? PALETTE.green : PALETTE.muted;

    $("metaDuration").textContent = formatDuration(metrics.durationMs);

    const noteEl = $("metaNoteBox");
    if (active.note && active.note.trim()) {
      noteEl.textContent = `Note: ${active.note}`;
      noteEl.classList.remove("hidden");
    } else {
      noteEl.classList.add("hidden");
    }

    // Comparison Delta Card
    const cmpCard = $("compareCard");
    if (cmp) {
      const cm = computeMetrics(cmp);
      cmpCard.classList.remove("hidden");
      $("compareSubtitle").textContent = `${active.appLabel} vs ${cmp.appLabel}`;
      const rows = [
        { label: "AVG FPS", diff: metrics.avgFps - cm.avgFps, unit: " FPS", higherGood: true, base: cm.avgFps.toFixed(1) },
        { label: "5% Low", diff: metrics.fivePercentLowFps - cm.fivePercentLowFps, unit: " FPS", higherGood: true, base: cm.fivePercentLowFps.toFixed(1) },
        { label: "0.1% Lows", diff: metrics.pointOnePercentLowFps - cm.pointOnePercentLowFps, unit: " FPS", higherGood: true, base: cm.pointOnePercentLowFps.toFixed(1) },
        { label: "Max Bat Temp", diff: metrics.maxTempC - cm.maxTempC, unit: "°C", higherGood: false, base: `${cm.maxTempC.toFixed(1)}°C` },
        { label: "AVG Power", diff: metrics.avgPowerW - cm.avgPowerW, unit: "W", higherGood: false, base: `${cm.avgPowerW.toFixed(2)}W` }
      ];
      $("compareGrid").innerHTML = rows.map((r) => {
        const sign = r.diff > 0.05 ? "+" : "";
        const isGood = Math.abs(r.diff) < 0.05 ? null : (r.higherGood ? r.diff > 0 : r.diff < 0);
        const cls = isGood === null ? "delta-neutral" : (isGood ? "delta-good" : "delta-bad");
        return `<div class="cmp-cell">
          <span class="kv-label">${r.label}</span>
          <span class="cmp-delta ${cls}">${sign}${r.diff.toFixed(2)}${r.unit}</span>
          <span class="muted small">vs ${r.base}</span>
        </div>`;
      }).join("");
    } else {
      cmpCard.classList.add("hidden");
    }

    // 3x3 KPI Grid
    $("kpiDate").textContent = active.startedAtText;
    if (active.samples.length) {
      const b0 = active.samples[0].batteryPct;
      const b1 = active.samples[active.samples.length - 1].batteryPct;
      $("kpiBatRange").textContent = `Battery ${b0}% → ${b1}%`;
    } else {
      $("kpiBatRange").textContent = "";
    }

    const kpis = [
      ["MAX", metrics.maxFps.toFixed(1), "FPS"],
      ["MIN", metrics.minFps.toFixed(1), "FPS"],
      ["AVG", metrics.avgFps.toFixed(1), "FPS"],
      ["5% Low", metrics.fivePercentLowFps.toFixed(1), "FPS"],
      ["0.1% Lows", metrics.pointOnePercentLowFps.toFixed(1), "FPS"],
      ["≥45FPS", `${metrics.smoothnessGe45Pct.toFixed(1)}%`, "Smoothness"],
      ["VARIANCE", metrics.varianceFps.toFixed(1), "FPS"],
      ["MAX", metrics.maxTempC.toFixed(1), "Temp °C"],
      ["AVG", metrics.avgPowerW.toFixed(2), "Power(W)"]
    ];
    $("kpiGrid").innerHTML = kpis.map(([top, big, bot]) => `
      <div class="kpi-cell">
        <span class="kpi-top">${top}</span>
        <span class="kpi-big">${big}</span>
        <span class="kpi-bot">${bot}</span>
      </div>
    `).join("");

    // Summary-only breakdown vs 8 charts
    const chartsEl = $("chartsGrid");
    const sumCard = $("summaryOnlyCard");
    chartsEl.innerHTML = "";
    state.chartEntries = [];

    if (!active.samples.length && active.summaryExtras) {
      sumCard.classList.remove("hidden");
      $("scrubStrip").classList.add("hidden");
      $("summaryDetailsGrid").innerHTML = Object.entries(active.summaryExtras).map(([k, v]) => `
        <div class="sum-item">
          <span class="kv-label">${escapeHtml(k)}</span>
          <span class="val mono">${escapeHtml(v)}</span>
        </div>
      `).join("");
    } else {
      sumCard.classList.add("hidden");
      const specs = buildChartSpecs(active, cmp);
      for (const spec of specs) {
        const card = document.createElement("div");
        card.className = "card chart-card";
        card.innerHTML = `
          <div class="chart-head-row">
            <h3 class="chart-title">${escapeHtml(spec.title)}</h3>
            <button type="button" class="chart-reset-btn hidden">Reset</button>
          </div>
          <div class="chart-canvas-wrap"><canvas class="chart-canvas"></canvas></div>
          <div class="chart-legend-chips"></div>
          <div class="chart-legend">${escapeHtml(spec.legend)}</div>
        `;
        const canvas = card.querySelector("canvas");
        const chipsBox = card.querySelector(".chart-legend-chips");
        const resetBtn = card.querySelector(".chart-reset-btn");
        const entry = { canvas, spec, geom: { padL: 42, cw: 300 } };
        state.chartEntries.push(entry);

        const syncChipsUi = () => {
          const curHi = spec.id in state.chartHighlights ? state.chartHighlights[spec.id] : null;
          resetBtn.classList.toggle("hidden", curHi === null);
          const btns = chipsBox.querySelectorAll(".legend-chip");
          btns.forEach((b, idx) => {
            const sr = spec.series[idx];
            const isSel = curHi === idx;
            const isDim = curHi !== null && !isSel;
            b.classList.toggle("active", isSel);
            b.classList.toggle("dimmed", isDim);
            b.style.borderColor = isSel ? sr.color : "";
            b.style.background = isSel ? `${sr.color}2e` : "";
          });
        };

        spec.series.forEach((sr, idx) => {
          const btn = document.createElement("button");
          btn.type = "button";
          btn.className = "legend-chip";
          btn.innerHTML = `<span class="legend-swatch" style="background:${sr.color}"></span><span>${escapeHtml(sr.name)}</span>`;
          btn.addEventListener("click", () => {
            const cur = spec.id in state.chartHighlights ? state.chartHighlights[spec.id] : null;
            state.chartHighlights[spec.id] = (cur === idx) ? null : idx;
            syncChipsUi();
            redrawAllCharts();
          });
          chipsBox.appendChild(btn);
        });

        resetBtn.addEventListener("click", () => {
          state.chartHighlights[spec.id] = null;
          syncChipsUi();
          redrawAllCharts();
        });
        syncChipsUi();

        const handlePointer = (clientX) => {
          const r = canvas.getBoundingClientRect();
          const x = clientX - r.left;
          const frac = Math.max(0, Math.min(1, (x - entry.geom.padL) / Math.max(1, entry.geom.cw)));
          const idx = Math.round(frac * Math.max(0, active.samples.length - 1));
          if (state.hoverChartId !== spec.id || idx !== state.hoverIndex || Math.abs(frac - state.hoverFrac) > 0.002) {
            state.hoverChartId = spec.id;
            state.hoverFrac = frac;
            state.hoverIndex = idx;
            redrawAllCharts();
          }
        };

        canvas.addEventListener("mousemove", (ev) => handlePointer(ev.clientX));
        canvas.addEventListener("touchstart", (ev) => {
          if (ev.touches.length) handlePointer(ev.touches[0].clientX);
        }, { passive: true });
        canvas.addEventListener("touchmove", (ev) => {
          if (ev.touches.length) handlePointer(ev.touches[0].clientX);
        }, { passive: true });
        canvas.addEventListener("mouseleave", () => {
          if (state.hoverChartId === spec.id) {
            state.hoverChartId = null;
            state.hoverFrac = -1;
            state.hoverIndex = -1;
            redrawAllCharts();
          }
        });
        chartsEl.appendChild(card);
      }

  function aggregateSessionThreads(samples) {
    const n = samples.length;
    if (!n) return [];
    const byTid = new Map();
    for (let i = 0; i < n; i++) {
      const list = samples[i].threads || [];
      for (const th of list) {
        if (!th || !th.tid || !th.name) continue;
        let rec = byTid.get(th.tid);
        if (!rec) {
          rec = { tid: th.tid, name: th.name, values: new Array(n).fill(0) };
          byTid.set(th.tid, rec);
        }
        rec.name = th.name || rec.name;
        rec.values[i] = Math.max(0, Math.min(100, toNum(th.cpuPercent, 0)));
      }
    }
    const out = [];
    for (const rec of byTid.values()) {
      let sum = 0;
      let max = 0;
      for (const v of rec.values) {
        sum += v;
        if (v > max) max = v;
      }
      out.push({
        tid: rec.tid,
        name: rec.name,
        avg: sum / n,
        max,
        values: rec.values
      });
    }
    out.sort((a, b) => (b.avg - a.avg) || (b.max - a.max));
    return out;
  }

  function drawThreadSparkline(canvas, values, color, yMax, durationMs) {
    const dpr = window.devicePixelRatio || 1;
    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(180, Math.round(rect.width));
    const cssH = Math.max(54, Math.round(rect.height));
    if (canvas.width !== Math.round(cssW * dpr) || canvas.height !== Math.round(cssH * dpr)) {
      canvas.width = Math.round(cssW * dpr);
      canvas.height = Math.round(cssH * dpr);
    }
    const ctx = canvas.getContext("2d");
    ctx.save();
    ctx.scale(dpr, dpr);
    ctx.clearRect(0, 0, cssW, cssH);

    const padL = 6;
    const padR = 6;
    const padT = 5;
    const padB = 16;
    const cw = Math.max(10, cssW - padL - padR);
    const ch = Math.max(8, cssH - padT - padB);
    const topMax = Math.max(5, yMax);

    ctx.strokeStyle = PALETTE.grid;
    ctx.lineWidth = 1;
    for (let i = 0; i <= 3; i++) {
      const y = padT + ch * (1 - i / 3);
      ctx.save();
      ctx.setLineDash([3, 3]);
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(padL + cw, y);
      ctx.stroke();
      ctx.restore();
    }

    ctx.font = "9.5px ui-monospace, Menlo, Consolas, monospace";
    ctx.fillStyle = PALETTE.muted;
    const durSec = Math.max(1, durationMs / 1000);
    for (let i = 0; i <= 5; i++) {
      const frac = i / 5;
      const x = padL + cw * frac;
      ctx.textAlign = i === 0 ? "left" : (i === 5 ? "right" : "center");
      const sec = Math.round(durSec * frac);
      const lbl = sec === 0 ? "0" : (sec >= 60 ? `${Math.floor(sec / 60)}m${sec % 60}s` : `${sec}s`);
      ctx.fillText(lbl, x, cssH - 3);
    }

    if (values.length) {
      ctx.strokeStyle = color;
      ctx.lineWidth = 1.8;
      ctx.lineCap = "round";
      ctx.lineJoin = "round";
      ctx.beginPath();
      const denom = Math.max(1, values.length - 1);
      for (let i = 0; i < values.length; i++) {
        const norm = Math.max(0, Math.min(1, values[i] / topMax));
        const x = padL + (i / denom) * cw;
        const y = padT + ch * (1 - norm);
        if (i === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      }
      ctx.stroke();
    }
    ctx.restore();
  }

  function renderThreadStats(session) {
    const card = $("threadStatsCard");
    const grid = $("threadStatsGrid");
    const threads = aggregateSessionThreads(session.samples || []);
    if (!threads.length) {
      card.classList.add("hidden");
      grid.innerHTML = "";
      return;
    }
    card.classList.remove("hidden");
    $("threadCountBadge").textContent = `${threads.length} threads`;
    $("threadStatsSub").textContent = `Top active threads in ${session.appLabel}`;
    grid.innerHTML = "";
    const durMs = computeMetrics(session).durationMs;
    const sparkEntries = [];

    for (const th of threads) {
      const color = (th.avg >= 50 || th.max >= 75)
        ? "#FF5722"
        : ((th.avg >= 15 || th.max >= 30) ? "#22C55E" : "#22D3EE");
      const yMax = th.max > 55 ? 100 : (th.max > 25 ? 60 : (th.max > 10 ? 30 : 15));
      const item = document.createElement("div");
      item.className = "thread-item-card";
      item.innerHTML = `
        <div class="thread-item-head">
          <div class="thread-item-title">
            <span class="thread-name">${escapeHtml(th.name)}</span>
            <span class="thread-tid mono">${th.tid}</span>
          </div>
          <span class="thread-metrics mono">AVG:${th.avg.toFixed(1)}% · MAX:${th.max.toFixed(1)}%</span>
        </div>
        <div class="thread-spark-wrap"><canvas class="thread-spark-canvas"></canvas></div>
      `;
      const canvas = item.querySelector("canvas");
      grid.appendChild(item);
      sparkEntries.push({ canvas, values: th.values, color, yMax });
    }
    requestAnimationFrame(() => {
      for (const se of sparkEntries) {
        drawThreadSparkline(se.canvas, se.values, se.color, se.yMax, durMs);
      }
    });
  }

      requestAnimationFrame(redrawAllCharts);
    }

    // Recorded Thread Statistics (below CPU Temperature)
    renderThreadStats(active);

    // Raw Table
    renderSampleTable(active);
  }

  function renderSampleTable(session) {
    const tbody = $("tableBody");
    const samples = session.samples || [];
    $("tableCount").textContent = `${samples.length} rows`;
    if (!samples.length) {
      tbody.innerHTML = `<tr><td colspan="13" style="text-align:center;color:${PALETTE.muted};padding:14px">Summary-only CSV (no per-second sample rows)</td></tr>`;
      return;
    }
    const limit = Math.min(samples.length, 600);
    const html = [];
    for (let i = 0; i < limit; i++) {
      const x = samples[i];
      html.push(`<tr>
        <td>${i + 1}</td>
        <td>${(x.elapsedMs / 1000).toFixed(1)}s</td>
        <td>${x.fps.toFixed(1)}</td>
        <td>${x.maxFrameTimeMs.toFixed(1)}ms</td>
        <td>${x.cpuTotalPct}%</td>
        <td>${x.cpuC0Mhz}/${x.cpuC1Mhz}/${x.cpuC2Mhz}</td>
        <td>${x.gpuMhz}</td>
        <td>${x.gpuPct}%</td>
        <td>${x.ddrMhz}</td>
        <td>${Math.abs(x.powerW).toFixed(2)}</td>
        <td>${x.batTempC.toFixed(1)}</td>
        <td>${x.cpuTempC.toFixed(1)}</td>
        <td>${x.batteryPct}%</td>
      </tr>`);
    }
    tbody.innerHTML = html.join("");
  }

  // ---- Export 1080px PerfCat Miuix Dark PNG Report directly in browser ----
  function exportReportPng() {
    const session = getActiveSession();
    if (!session) return;
    const metrics = computeMetrics(session);
    const specs = buildChartSpecs(session, getCompareSession());
    const W = 1080;
    const M = 36;
    const GAP = 24;
    const metaH = 260;
    const kpiH = 320;
    const chartH = 285;
    const totalH = M + metaH + GAP + kpiH + GAP + specs.length * (chartH + GAP) + 80;

    const canvas = document.createElement("canvas");
    canvas.width = W;
    canvas.height = totalH;
    const ctx = canvas.getContext("2d");

    ctx.fillStyle = PALETTE.bg;
    ctx.fillRect(0, 0, W, totalH);

    function roundCard(x, y, w, h, rad = 24) {
      ctx.beginPath();
      ctx.roundRect(x, y, w, h, rad);
      ctx.fillStyle = PALETTE.card;
      ctx.fill();
      ctx.strokeStyle = PALETTE.border;
      ctx.lineWidth = 1.5;
      ctx.stroke();
    }

    let y = M;
    roundCard(M, y, W - M * 2, metaH);
    ctx.fillStyle = PALETTE.text;
    ctx.font = "700 36px -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif";
    ctx.fillText(session.appLabel, M + 28, y + 58);
    ctx.fillStyle = PALETTE.muted;
    ctx.font = "400 22px ui-monospace, Menlo, monospace";
    ctx.fillText(`${session.packageName}  •  ${session.platform}  •  ${session.model}`, M + 28, y + 96);

    // Pill bar
    ctx.beginPath();
    ctx.roundRect(M + 24, y + 134, W - M * 2 - 48, 96, 16);
    ctx.fillStyle = PALETTE.pill;
    ctx.fill();
    const cols = [
      ["Graphics API", session.graphicsApi || "Unknown", /vulkan/i.test(session.graphicsApi) ? PALETTE.orange : PALETTE.sky],
      ["Render Viewport", session.renderResolution || "N/A", PALETTE.green],
      ["Duration", formatDuration(metrics.durationMs), PALETTE.text]
    ];
    const cw3 = (W - M * 2 - 48) / 3;
    cols.forEach(([l, v, col], idx) => {
      const cx = M + 24 + cw3 * idx + cw3 / 2;
      ctx.textAlign = "center";
      ctx.fillStyle = PALETTE.muted;
      ctx.font = "500 18px sans-serif";
      ctx.fillText(l, cx, y + 168);
      ctx.fillStyle = col;
      ctx.font = "700 24px sans-serif";
      ctx.fillText(v, cx, y + 206);
    });
    ctx.textAlign = "left";
    y += metaH + GAP;

    // 3x3 KPI Card
    roundCard(M, y, W - M * 2, kpiH);
    ctx.fillStyle = PALETTE.muted;
    ctx.font = "400 20px sans-serif";
    ctx.fillText(session.startedAtText, M + 28, y + 40);
    const kpis = [
      ["MAX", metrics.maxFps.toFixed(1), "FPS"],
      ["MIN", metrics.minFps.toFixed(1), "FPS"],
      ["AVG", metrics.avgFps.toFixed(1), "FPS"],
      ["5% LOW", metrics.fivePercentLowFps.toFixed(1), "FPS"],
      ["0.1% LOWS", metrics.pointOnePercentLowFps.toFixed(1), "FPS"],
      ["≥45FPS", `${metrics.smoothnessGe45Pct.toFixed(1)}%`, "Smoothness"],
      ["VARIANCE", metrics.varianceFps.toFixed(1), "FPS"],
      ["MAX", metrics.maxTempC.toFixed(1), "Temp °C"],
      ["AVG", metrics.avgPowerW.toFixed(2), "Power(W)"]
    ];
    const kw = (W - M * 2 - 40) / 3;
    const kh = (kpiH - 64) / 3;
    kpis.forEach(([t, b, u], i) => {
      const cx = M + 20 + (i % 3) * kw + kw / 2;
      const cy = y + 58 + Math.floor(i / 3) * kh;
      ctx.textAlign = "center";
      ctx.fillStyle = PALETTE.muted;
      ctx.font = "500 16px sans-serif";
      ctx.fillText(t, cx, cy + 16);
      ctx.fillStyle = PALETTE.sky;
      ctx.font = "700 32px sans-serif";
      ctx.fillText(b, cx, cy + 52);
      ctx.fillStyle = PALETTE.muted;
      ctx.font = "400 15px sans-serif";
      ctx.fillText(u, cx, cy + 72);
    });
    ctx.textAlign = "left";
    y += kpiH + GAP;

    // Render each chart into the export PNG
    for (const sp of specs) {
      roundCard(M, y, W - M * 2, chartH);
      ctx.fillStyle = PALETTE.text;
      ctx.font = "600 24px sans-serif";
      ctx.fillText(sp.title, M + 26, y + 40);

      const off = document.createElement("canvas");
      const cw = W - M * 2 - 36;
      const ch = chartH - 94;
      off.style.width = `${cw}px`;
      off.style.height = `${ch}px`;
      off.width = cw;
      off.height = ch;
      // Draw directly onto export canvas region
      drawChartIntoRect(ctx, sp, metrics.durationMs, M + 18, y + 54, cw, ch);

      ctx.fillStyle = PALETTE.muted;
      ctx.font = "400 18px sans-serif";
      ctx.fillText(sp.legend, M + 26, y + chartH - 18);
      y += chartH + GAP;
    }

    ctx.textAlign = "center";
    ctx.fillStyle = PALETTE.muted;
    ctx.font = "500 19px sans-serif";
    ctx.fillText(`PerfCat Web Analyzer  •  ${new Date().toISOString().slice(0, 16).replace("T", " ")}`, W / 2, totalH - 30);

    const a = document.createElement("a");
    const safeName = session.appLabel.replace(/[^a-zA-Z0-9._-]+/g, "_");
    a.download = `PerfCat_${safeName}_web_report.png`;
    a.href = canvas.toDataURL("image/png");
    a.click();
  }

  function drawChartIntoRect(ctx, spec, durationMs, rx, ry, rw, rh) {
    const hasRight = spec.rightRange !== null;
    const padL = 64;
    const padR = hasRight ? 54 : 14;
    const padT = 10;
    const padB = 26;
    const cw = rw - padL - padR;
    const ch = rh - padT - padB;
    const [lMin, lMaxRaw] = spec.leftRange;
    const lMax = Math.max(lMaxRaw, lMin + 1);
    const [rMin, rMaxRaw] = spec.rightRange || [0, 100];
    const rMax = Math.max(rMaxRaw, rMin + 1);

    ctx.font = "16px ui-monospace, Menlo, monospace";
    ctx.fillStyle = PALETTE.muted;
    ctx.strokeStyle = PALETTE.grid;
    ctx.lineWidth = 1.4;

    for (let i = 0; i <= 4; i++) {
      const frac = i / 4;
      const gy = ry + padT + ch * (1 - frac);
      ctx.save();
      ctx.setLineDash([6, 6]);
      ctx.beginPath();
      ctx.moveTo(rx + padL, gy);
      ctx.lineTo(rx + padL + cw, gy);
      ctx.stroke();
      ctx.restore();
      ctx.textAlign = "right";
      ctx.fillText(fmtTick(lMin + (lMax - lMin) * frac), rx + padL - 8, gy + 5);
      if (hasRight) {
        ctx.textAlign = "left";
        ctx.fillText(fmtTick(rMin + (rMax - rMin) * frac), rx + padL + cw + 8, gy + 5);
      }
    }

    ctx.textAlign = "center";
    const durSec = Math.max(1, durationMs / 1000);
    for (let i = 0; i <= 4; i++) {
      const frac = i / 4;
      const gx = rx + padL + cw * frac;
      const sec = Math.round(durSec * frac);
      ctx.fillText(sec >= 60 ? `${Math.floor(sec / 60)}m${sec % 60}s` : `${sec}s`, gx, ry + rh - 4);
    }

    for (const sr of spec.series) {
      const vals = sr.values;
      if (!vals || !vals.length) continue;
      const minV = sr.useRightAxis && hasRight ? rMin : lMin;
      const maxV = sr.useRightAxis && hasRight ? rMax : lMax;
      const span = Math.max(0.001, maxV - minV);
      if (sr.asBars) {
        ctx.fillStyle = sr.color;
        const step = cw / Math.max(1, vals.length);
        const bw = Math.max(2, step * 0.65);
        for (let i = 0; i < vals.length; i++) {
          const norm = Math.max(0, Math.min(1, (vals[i] - minV) / span));
          const bx = rx + padL + i * step;
          const topY = ry + padT + ch * (1 - norm);
          ctx.fillRect(bx, topY, bw, ry + padT + ch - topY);
        }
      } else {
        ctx.save();
        ctx.strokeStyle = sr.color;
        ctx.lineWidth = 2.6;
        ctx.lineCap = "round";
        ctx.lineJoin = "round";
        if (sr.dashed) ctx.setLineDash([7, 5]);
        ctx.beginPath();
        const denom = Math.max(1, vals.length - 1);
        for (let i = 0; i < vals.length; i++) {
          const norm = Math.max(0, Math.min(1, (vals[i] - minV) / span));
          const x = rx + padL + (i / denom) * cw;
          const y = ry + padT + ch * (1 - norm);
          if (i === 0) ctx.moveTo(x, y);
          else ctx.lineTo(x, y);
        }
        ctx.stroke();
        ctx.restore();
      }
    }
    ctx.textAlign = "left";
  }

  // ---- Built-in Demo Sample Generator (matches real PerfCat detailed CSV schema) ----
  function generateDemoSession() {
    const samples = [];
    for (let i = 0; i < 120; i++) {
      const t = i * 1000;
      const loadWave = 0.5 + 0.5 * Math.sin(i / 14);
      const stutter = (i === 43 || i === 89) ? 14 : 0;
      const fps = Math.max(38, Math.min(60.2, 59.4 - loadWave * 4.2 - stutter + (Math.sin(i * 1.7) * 0.8)));
      const baseFt = 1000 / fps;
      const spikes = [
        baseFt,
        baseFt * 1.04,
        stutter ? baseFt * 2.1 : baseFt * 0.98,
        baseFt * 1.08
      ];
      samples.push({
        elapsedMs: t,
        fps,
        maxFrameTimeMs: Math.max(...spikes),
        frameTimeSpikes: spikes,
        cpuTotalPct: Math.round(34 + loadWave * 24),
        cpuC0Pct: Math.round(42 + loadWave * 22),
        cpuC1Pct: Math.round(38 + loadWave * 28),
        cpuC2Pct: Math.round(48 + loadWave * 35),
        cpuC0Mhz: Math.round(1400 + loadWave * 600),
        cpuC1Mhz: Math.round(2100 + loadWave * 900),
        cpuC2Mhz: Math.round(2600 + loadWave * 750),
        cpuTempC: 58 + i * 0.14 + loadWave * 6.5,
        batTempC: 34.5 + i * 0.045,
        gpuMhz: Math.round(780 + loadWave * 520),
        gpuPct: Math.round(52 + loadWave * 38),
        ddrMhz: loadWave > 0.45 ? 6400 : 4266,
        powerW: 4.8 + loadWave * 2.4,
        batteryPct: Math.max(10, 78 - Math.floor(i / 35)),
        threads: [
          { tid: 7127, name: "Render thread", cpuPercent: Number((62 + loadWave * 26 + Math.sin(i * 0.9) * 4).toFixed(1)) },
          { tid: 7413, name: "Server thread", cpuPercent: Number((34 + loadWave * 24 + Math.cos(i * 0.7) * 5).toFixed(1)) },
          { tid: 7419, name: "Worker-Main-1", cpuPercent: Number((21 + loadWave * 14).toFixed(1)) },
          { tid: 7420, name: "Worker-Main-2", cpuPercent: Number((19 + loadWave * 13).toFixed(1)) },
          { tid: 11226, name: "Netty Epoll", cpuPercent: Number((4.5 + loadWave * 3.2).toFixed(1)) },
          { tid: 7282, name: "Sound engine", cpuPercent: Number((3.2 + Math.abs(Math.sin(i * 0.4)) * 3.8).toFixed(1)) }
        ]
      });
    }
    return {
      id: `demo_${Date.now()}`,
      sourceKind: "Sample Demo",
      fileName: "PerfCat_sample_detailed.csv",
      appLabel: "Sample Session (Demo)",
      packageName: "com.example.benchmark",
      startedAtText: "Sample Data — Drop your own PerfCat CSV",
      platform: "Sample SoC",
      model: "Android Device",
      sdkInt: "SDK(36)",
      graphicsApi: "Vulkan",
      renderResolution: "1600×720",
      maxCpuMhz: 3350,
      maxGpuMhz: 1300,
      maxDdrMhz: 6400,
      note: "Built-in preview sample. Drop any PerfCat *_detailed.csv or *_summary.csv to analyze your real run.",
      samples
    };
  }

  function escapeHtml(s) {
    return String(s)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  async function handleFiles(fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    let added = 0;
    for (const file of files) {
      try {
        const text = await file.text();
        const sessions = parseInputFile(file.name, text);
        for (const s of sessions) {
          state.sessions.push(s);
          state.activeId = s.id;
          added++;
        }
      } catch (err) {
        alert(`Could not parse ${file.name}: ${err.message}`);
      }
    }
    if (added > 0) {
      state.hoverIndex = -1;
      state.hoverFrac = -1;
      state.hoverChartId = null;
      state.chartHighlights = {};
      renderUI();
    }
  }

  // ---- Wire Events ----
  $("fileInput").addEventListener("change", (ev) => {
    handleFiles(ev.target.files);
    ev.target.value = "";
  });

  const dz = $("dropZone");
  ["dragenter", "dragover"].forEach((evt) => {
    dz.addEventListener(evt, (ev) => {
      ev.preventDefault();
      dz.classList.add("drag-over");
    });
    document.body.addEventListener(evt, (ev) => ev.preventDefault());
  });
  ["dragleave", "drop"].forEach((evt) => {
    dz.addEventListener(evt, (ev) => {
      ev.preventDefault();
      dz.classList.remove("drag-over");
    });
  });
  document.body.addEventListener("drop", (ev) => {
    ev.preventDefault();
    if (ev.dataTransfer?.files?.length) handleFiles(ev.dataTransfer.files);
  });

  const loadDemo = () => {
    const demo = generateDemoSession();
    state.sessions.push(demo);
    state.activeId = demo.id;
    state.hoverIndex = -1;
    state.hoverFrac = -1;
    state.hoverChartId = null;
    state.chartHighlights = {};
    renderUI();
  };
  $("btnDemo").addEventListener("click", loadDemo);
  $("btnDemoHero").addEventListener("click", loadDemo);

  $("compareSelect").addEventListener("change", (ev) => {
    state.compareId = ev.target.value;
    renderUI();
  });

  $("btnToggleTable").addEventListener("click", () => {
    $("tableCard").classList.toggle("hidden");
  });

  $("btnClearAll").addEventListener("click", () => {
    state.sessions = [];
    state.activeId = null;
    state.compareId = "";
    state.hoverIndex = -1;
    state.hoverFrac = -1;
    state.hoverChartId = null;
    state.chartHighlights = {};
    renderUI();
  });

  $("btnExportPng").addEventListener("click", exportReportPng);

  window.addEventListener("resize", () => {
    if (state.chartEntries.length) requestAnimationFrame(redrawAllCharts);
  });
})();
