"""Run the Nimbus AI Runtime benchmark on a connected phone and print result tables.

Usage:
    uv run python bench/run.py --label base --workloads finance,chat,followup,image,audio --cold 5
    uv run python bench/run.py --label gpu --backend GPU --workloads finance,chat

Raw results go to var/bench/<label>/. The phone must have the runtime (debug build) and the bench app installed.
"""
import argparse
import json
import re
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RUNTIME = "com.nimbus.ai.runtime"
BENCH = "com.nimbus.ai.bench"
PREFS = "shared_prefs/runtime_settings_v2.xml"


def adb(*args: str, stdin: str | None = None) -> str:
    return subprocess.run(["adb", *args], input=stdin, capture_output=True, text=True, check=False).stdout


def shell(*args: str) -> str:
    return adb("shell", *args)


def set_backend(backend: str) -> None:
    """Writes the runtime's backend setting. The runtime must be stopped first."""
    shell("am", "force-stop", RUNTIME)
    xml = adb("exec-out", "run-as", RUNTIME, "cat", PREFS)
    if "<map" not in xml:
        xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n</map>\n"
    entry = f'<string name="backend">{backend}</string>'
    if 'name="backend"' in xml:
        xml = re.sub(r'<string name="backend">[^<]*</string>', entry, xml)
    else:
        xml = xml.replace("</map>", f"    {entry}\n</map>")
    adb("exec-in", "run-as", RUNTIME, "sh", "-c", f"cat > {PREFS}", stdin=xml)


def runtime_pss_kb() -> int:
    match = re.search(r"TOTAL PSS:\s+(\d+)", shell("dumpsys", "meminfo", RUNTIME))
    return int(match.group(1)) if match else 0


def run_bench(label: str, workloads: str, runs: int, warmup: int, mtp: str | None, context: int) -> tuple[dict, int]:
    adb("exec-out", "run-as", BENCH, "rm", "-f", f"files/results/{label}.json", f"files/results/{label}.done")
    # Other apps' sessions pin the engine profile, so every run starts from a stopped runtime.
    shell("am", "force-stop", RUNTIME)
    time.sleep(2)
    command = ["am", "start", "-S", "-W", "-n", f"{BENCH}/.BenchActivity", "--es", "label", label, "--es", "workloads", workloads,
               "--ei", "runs", str(runs), "--ei", "warmup", str(warmup), "--ei", "context", str(context)]
    if mtp is not None:
        command += ["--ez", "mtp", mtp]
    shell(*command)
    peak = 0
    while adb("exec-out", "run-as", BENCH, "cat", f"files/results/{label}.done").strip() != "done":
        peak = max(peak, runtime_pss_kb())
        time.sleep(2)
    raw = ""
    for _ in range(10):
        raw = adb("exec-out", "run-as", BENCH, "cat", f"files/results/{label}.json")
        if raw.strip().startswith("{"):
            break
        time.sleep(1)
    result = json.loads(raw)
    if "error" in result:
        sys.exit(f"{label}: {result['error']}")
    return result, peak


def energy_mah(sample: dict) -> float | None:
    """Integrates the 250 ms current samples. None while the phone charges."""
    if sample["plugged"] or not sample["currentSamplesMicroA"]:
        return None
    return sum(abs(c) for c in sample["currentSamplesMicroA"]) * 0.25 / 3600 / 1000


def percentile(values: list[float], p: float) -> float:
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, round(p * (len(ordered) - 1)))]


def summarise(name: str, samples: list[dict]) -> dict:
    def stat(key: str) -> list[float]:
        return [s[key] for s in samples]
    energy = [e for e in (energy_mah(s) for s in samples) if e is not None]
    return {
        "workload": name,
        "runs": len(samples),
        "backend": samples[0]["backend"],
        "promptTokens": int(statistics.median(stat("promptTokens"))),
        "outputTokens": int(statistics.median(stat("outputTokens"))),
        "ttftP50": statistics.median(stat("timeToFirstTokenMs")),
        "ttftP95": percentile(stat("timeToFirstTokenMs"), 0.95),
        "totalP50": statistics.median(stat("totalMs")),
        "decodeTps": statistics.median(stat("decodeTokensPerSecond")),
        "energyMah": statistics.median(energy) if energy else None,
        "maxTempC": max(s["batteryTempTenthsC"] for s in samples) / 10,
        "maxThermal": max(s["thermalStatusAfter"] for s in samples),
    }


def environment(result: dict) -> dict:
    version = re.search(r"versionName=(\S+)", shell("dumpsys", "package", RUNTIME))
    commit = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
    dirty = bool(subprocess.run(["git", "status", "--porcelain", "--", "ai-runtime"], cwd=ROOT, capture_output=True, text=True).stdout.strip())
    before = result["runtimeBefore"]
    return {
        **result["device"],
        "runtimeVersion": version.group(1) if version else "unknown",
        "commit": commit + ("+changes" if dirty else ""),
        "model": before.get("model"),
        "plan": result["plan"],
    }


def table(rows: list[dict]) -> str:
    lines = [
        "| Workload | Backend | Prompt / output tokens | First token p50 | First token p95 | Total p50 | Decode tok/s | Energy per answer | Peak PSS | Max battery temp |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in rows:
        energy = f"{r['energyMah']:.2f} mAh" if r["energyMah"] is not None else "n/a (charging)"
        lines.append(
            f"| {r['workload']} | {r['backend']} | {r['promptTokens']} / {r['outputTokens']} | {r['ttftP50']:.0f} ms | {r['ttftP95']:.0f} ms | "
            f"{r['totalP50'] / 1000:.1f} s | {r['decodeTps']:.1f} | {energy} | {r['peakPssMb']} MB | {r['maxTempC']:.1f} °C |"
        )
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--label", required=True)
    parser.add_argument("--workloads", default="finance,chat,followup,image,audio")
    parser.add_argument("--runs", type=int, default=5)
    parser.add_argument("--warmup", type=int, default=1)
    parser.add_argument("--cold", type=int, default=0, help="Cold-start runs, each after the runtime is stopped")
    parser.add_argument("--backend", choices=["AUTO", "CPU", "GPU", "NPU"])
    parser.add_argument("--mtp", choices=["true", "false"])
    parser.add_argument("--context", type=int, default=4096)
    args = parser.parse_args()

    out = ROOT / "var" / "bench" / args.label
    out.mkdir(parents=True, exist_ok=True)
    if args.backend:
        set_backend(args.backend)
    rows, env = [], None
    if args.workloads:
        result, peak = run_bench(args.label, args.workloads, args.runs, args.warmup, args.mtp, args.context)
        (out / "warm.json").write_text(json.dumps(result, indent=2))
        env = environment(result)
        for name, samples in result["workloads"].items():
            rows.append({**summarise(name, samples), "peakPssMb": peak // 1024})
    cold = []
    for index in range(args.cold):
        result, peak = run_bench(f"{args.label}-cold{index}", "cold", 1, 0, args.mtp, args.context)
        (out / f"cold{index}.json").write_text(json.dumps(result, indent=2))
        env = env or environment(result)
        cold += result["workloads"]["cold"]
    if cold:
        rows.append({**summarise("cold start", cold), "peakPssMb": peak // 1024})
    (out / "summary.json").write_text(json.dumps({"environment": env, "rows": rows}, indent=2))
    plan = env["plan"]
    print(f"{env['model']} on {env['soc']} · Android {env['android']} · runtime {env['runtimeVersion']} ({env['commit']}) · "
          f"context {plan['context']} · MTP {plan['mtp'] if plan['mtp'] is not None else 'default'} · {args.runs} runs after {args.warmup} warm-up")
    print()
    print(table(rows))


if __name__ == "__main__":
    main()
