"""Benchmark Lab 4 MapReduce pipeline via harness.py and generate report charts."""

from __future__ import annotations

import argparse
import csv
import math
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

import matplotlib.pyplot as plt


LAB_DIR = Path(__file__).resolve().parent.parent
OUT_DIR = LAB_DIR / "out"
RESULTS_DIR = LAB_DIR / "results"
PLOTS_DIR = LAB_DIR / "plots"

sys.path.insert(0, str(LAB_DIR))
import harness  # noqa: E402


def run_single_measurement(level: int, partitions: int, map_workers: int, seed: int) -> dict[str, object]:
    broker = harness.Broker(level, seed, partitions)
    original_dispatch = broker.dispatch
    timing = {"first_ns": None, "last_ns": None}

    def timed_dispatch(client, line):
        now_ns = time.perf_counter_ns()
        if timing["first_ns"] is None:
            timing["first_ns"] = now_ns
        response = original_dispatch(client, line)
        timing["last_ns"] = time.perf_counter_ns()
        return response

    broker.dispatch = timed_dispatch

    with harness.Server(("127.0.0.1", 0), harness.Handler) as server:
        server.broker = broker
        server_thread = threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True)
        server_thread.start()
        try:
            host, port = server.server_address
            command = [
                "java",
                "-cp",
                str(OUT_DIR),
                "Main",
                host,
                str(port),
                str(map_workers),
                str(partitions),
                str(level),
            ]
            completed = subprocess.run(command, cwd=str(LAB_DIR), capture_output=True, text=True)
        finally:
            server.shutdown()
            server_thread.join()

    if completed.returncode != 0:
        raise RuntimeError(
            f"Worker failed (level={level}, P={partitions}):\n{completed.stderr}\n{broker.error}"
        )
    check_error = broker.check()
    if check_error is not None:
        raise RuntimeError(f"Broker check failed (level={level}, P={partitions}): {check_error}")

    elapsed_ms = (timing["last_ns"] - timing["first_ns"]) / 1_000_000.0
    return {
        "level": level,
        "partitions": partitions,
        "map_workers": map_workers,
        "elapsed_ms": elapsed_ms,
        "paid_orders": sum(broker.paid.values()),
        "shuffle_records": sum(len(log) for log in broker.logs),
        "partition_counts": str([len(log) for log in broker.logs]),
        "dlq_total": sum(broker.dlq.values()),
        "dlq_unique": len(broker.dlq),
        "redeliveries": sum(count - 1 for count in broker.attempts.values()),
    }


def run_benchmarks(
    partition_counts: list[int],
    runs_per_point: int,
    warmup_runs: int,
    seed: int,
) -> tuple[list[dict[str, object]], list[dict[str, object]]]:
    scaling_rows: list[dict[str, object]] = []
    traffic_rows: list[dict[str, object]] = []

    for level in (1, 2):
        for partitions in partition_counts:
            for _ in range(warmup_runs):
                run_single_measurement(level, partitions, partitions, seed)

            measured_times: list[float] = []
            last_metrics: dict[str, object] = {}
            for run_index in range(1, runs_per_point + 1):
                metrics = run_single_measurement(level, partitions, partitions, seed)
                measured_times.append(float(metrics["elapsed_ms"]))
                last_metrics = metrics
                print(
                    f"  level={level} P={partitions:2d} run {run_index}/{runs_per_point}: "
                    f"{metrics['elapsed_ms']:.1f} ms (shuffle={metrics['shuffle_records']})",
                    flush=True,
                )

            mean_ms = statistics.mean(measured_times)
            median_ms = statistics.median(measured_times)
            stdev_ms = statistics.stdev(measured_times) if len(measured_times) > 1 else 0.0

            scaling_rows.append(
                {
                    "level": level,
                    "partitions": partitions,
                    "map_workers": partitions,
                    "runs": runs_per_point,
                    "mean_ms": round(mean_ms, 2),
                    "median_ms": round(median_ms, 2),
                    "min_ms": round(min(measured_times), 2),
                    "max_ms": round(max(measured_times), 2),
                    "stdev_ms": round(stdev_ms, 2),
                    "shuffle_records": last_metrics["shuffle_records"],
                    "partition_counts": last_metrics["partition_counts"],
                }
            )

    for level in (1, 2, 3, 4):
        metrics = run_single_measurement(level, partitions=4, map_workers=4, seed=seed)
        traffic_rows.append(
            {
                "level": level,
                "partitions": 4,
                "map_workers": 4,
                "paid_orders": metrics["paid_orders"],
                "shuffle_records": metrics["shuffle_records"],
                "partition_counts": metrics["partition_counts"],
                "dlq_total": metrics["dlq_total"],
                "dlq_unique": metrics["dlq_unique"],
                "redeliveries": metrics["redeliveries"],
                "elapsed_ms": round(float(metrics["elapsed_ms"]), 2),
            }
        )
        print(
            f"  traffic level={level}: shuffle={metrics['shuffle_records']} "
            f"dlq={metrics['dlq_total']}({metrics['dlq_unique']}) "
            f"redeliveries={metrics['redeliveries']} time={metrics['elapsed_ms']:.1f} ms",
            flush=True,
        )

    return scaling_rows, traffic_rows


def write_csv(path: Path, rows: list[dict[str, object]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as file_handle:
        writer = csv.DictWriter(file_handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)


def read_csv(path: Path) -> list[dict[str, str]]:
    with path.open("r", encoding="utf-8", newline="") as file_handle:
        return list(csv.DictReader(file_handle))


def plot_scalability(scaling_rows: list[dict[str, str]], output_path: Path) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)

    series: dict[int, list[tuple[int, float, float]]] = {1: [], 2: []}
    for row in scaling_rows:
        level = int(row["level"])
        partitions = int(row["partitions"])
        mean_ms = float(row["mean_ms"])
        stdev_ms = float(row["stdev_ms"])
        series[level].append((partitions, mean_ms, stdev_ms))

    for level in series:
        series[level].sort(key=lambda item: item[0])

    partitions_axis = [item[0] for item in series[1]]
    level1_means = [item[1] for item in series[1]]
    level1_stds = [item[2] for item in series[1]]
    level2_means = [item[1] for item in series[2]]
    level2_stds = [item[2] for item in series[2]]

    fig, ax = plt.subplots(figsize=(8.2, 4.8), dpi=150)

    ax.errorbar(
        partitions_axis,
        level1_means,
        yerr=level1_stds,
        fmt="o-",
        color="#d95f02",
        linewidth=2.2,
        markersize=6.5,
        capsize=4,
        label="Level 1 — без Combiner (33 422 записей в shuffle)",
    )
    ax.errorbar(
        partitions_axis,
        level2_means,
        yerr=level2_stds,
        fmt="s-",
        color="#1b9e77",
        linewidth=2.2,
        markersize=6.5,
        capsize=4,
        label="Level 2 — с Combiner (1 200 записей в shuffle)",
    )

    ax.axvline(
        x=8,
        color="#666666",
        linestyle="--",
        linewidth=1.2,
        alpha=0.8,
        label="8 уникальных категорий (потолок партиций)",
    )

    max_y = max(max(level1_means), max(level2_means))

    for x_val, y_val, std_val in zip(partitions_axis, level1_means, level1_stds):
        ax.annotate(
            f"{y_val:.0f} мс",
            (x_val, y_val + std_val),
            xytext=(0, 6),
            textcoords="offset points",
            ha="center",
            va="bottom",
            fontsize=8.5,
            color="#a64600",
            fontweight="bold",
        )
    for x_val, y_val, std_val in zip(partitions_axis, level2_means, level2_stds):
        ax.annotate(
            f"{y_val:.0f} мс",
            (x_val, y_val - std_val),
            xytext=(0, -6),
            textcoords="offset points",
            ha="center",
            va="top",
            fontsize=8.5,
            color="#0f6b4e",
            fontweight="bold",
        )

    ax.set_title("Масштабируемость: время работы MapReduce от числа партиций P", fontsize=12, pad=10)
    ax.set_xlabel("Число партиций и Map-воркеров (P)", fontsize=10.5)
    ax.set_ylabel("Среднее время выполнения, мс (± σ)", fontsize=10.5)
    ax.set_xticks(partitions_axis)
    ax.set_ylim(0, max_y * 1.28)
    ax.grid(True, linestyle=":", alpha=0.65)
    ax.legend(loc="upper right", frameon=True, fontsize=9)
    fig.tight_layout()
    fig.savefig(output_path)
    plt.close(fig)


def plot_shuffle_traffic(traffic_rows: list[dict[str, str]], output_path: Path) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)

    by_level = {int(row["level"]): int(row["shuffle_records"]) for row in traffic_rows}
    selected_levels = [1, 2, 4]
    labels = [
        "Level 1\n(без Combiner)",
        "Level 2\n(с Combiner)",
        "Level 4\n(Combiner + сбои сети)",
    ]
    values = [by_level[level] for level in selected_levels]
    colors = ["#d95f02", "#1b9e77", "#7570b3"]

    compression_ratio = by_level[1] / by_level[2]
    duplicate_delta = by_level[4] - by_level[2]

    fig, (ax_main, ax_zoom) = plt.subplots(
        1,
        2,
        figsize=(9.8, 4.7),
        dpi=150,
        gridspec_kw={"width_ratios": [1.45, 1.0]},
    )

    bars_main = ax_main.bar(labels, values, color=colors, width=0.55, edgecolor="#222222", linewidth=0.7)
    ax_main.set_title("Записи в журнале shuffle (общий масштаб)", fontsize=11.5, pad=10)
    ax_main.set_ylabel("Количество записей в shuffle", fontsize=10)
    ax_main.set_ylim(0, values[0] * 1.18)
    ax_main.grid(True, axis="y", linestyle=":", alpha=0.65)

    for bar, val in zip(bars_main, values):
        ax_main.text(
            bar.get_x() + bar.get_width() / 2.0,
            val + values[0] * 0.02,
            f"{val:,}".replace(",", " "),
            ha="center",
            va="bottom",
            fontsize=9.5,
            fontweight="bold",
        )

    ax_main.annotate(
        f"Сжатие Combiner:\nв {compression_ratio:.1f}× раза",
        xy=(1, values[1] + values[0] * 0.11),
        xytext=(1.15, values[0] * 0.54),
        ha="center",
        fontsize=9.5,
        fontweight="bold",
        color="#0f6b4e",
        bbox={"boxstyle": "round,pad=0.35", "facecolor": "#eef8f4", "edgecolor": "#1b9e77"},
        arrowprops={"arrowstyle": "->", "color": "#1b9e77", "lw": 1.4},
    )

    zoom_labels = ["Level 2\n(без сбоев)", "Level 4\n(6 обрывов TCP)"]
    zoom_values = [by_level[2], by_level[4]]
    zoom_colors = ["#1b9e77", "#7570b3"]
    bars_zoom = ax_zoom.bar(zoom_labels, zoom_values, color=zoom_colors, width=0.48, edgecolor="#222222", linewidth=0.7)
    ax_zoom.set_title("Увеличено: Level 2 vs Level 4", fontsize=11.5, pad=10)
    ax_zoom.set_ylabel("Количество записей в shuffle", fontsize=10)
    zoom_floor = math.floor((min(zoom_values) - 100) / 50) * 50
    zoom_ceil = math.ceil((max(zoom_values) + 95) / 50) * 50
    ax_zoom.set_ylim(max(0, zoom_floor), zoom_ceil)
    ax_zoom.grid(True, axis="y", linestyle=":", alpha=0.65)

    for bar, val in zip(bars_zoom, zoom_values):
        ax_zoom.text(
            bar.get_x() + bar.get_width() / 2.0,
            val + (zoom_ceil - zoom_floor) * 0.02,
            f"{val:,}".replace(",", " "),
            ha="center",
            va="bottom",
            fontsize=9.5,
            fontweight="bold",
        )

    ax_zoom.annotate(
        f"+{duplicate_delta} дубля\n(отфильтрованы по key)",
        xy=(0.76, zoom_values[1] - 4),
        xytext=(0.15, zoom_values[1] + (zoom_ceil - zoom_floor) * 0.22),
        ha="center",
        fontsize=8.8,
        fontweight="bold",
        color="#4c4688",
        bbox={"boxstyle": "round,pad=0.3", "facecolor": "#f3f2fb", "edgecolor": "#7570b3"},
        arrowprops={"arrowstyle": "->", "color": "#7570b3", "lw": 1.3},
    )

    fig.suptitle("Сетевой трафик: количество записей в журнале shuffle (seed=404)", fontsize=12.5, y=0.99)
    fig.tight_layout(rect=(0, 0, 1, 0.95))
    fig.savefig(output_path)
    plt.close(fig)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--partitions", default="1,2,4,8,12", help="Comma-separated P values")
    parser.add_argument("--runs", type=int, default=5, help="Measured runs per (level, P) point")
    parser.add_argument("--warmup", type=int, default=1, help="Warmup runs per (level, P) point")
    parser.add_argument("--seed", type=int, default=404, help="Dataset RNG seed")
    parser.add_argument("--plot-only", action="store_true", help="Only regenerate plots from saved CSVs")
    args = parser.parse_args()

    scaling_csv = RESULTS_DIR / "scaling.csv"
    traffic_csv = RESULTS_DIR / "traffic.csv"

    if not args.plot_only:
        partition_counts = [int(item.strip()) for item in args.partitions.split(",") if item.strip()]
        print(f"Running benchmarks for P={partition_counts}, runs={args.runs}, warmup={args.warmup}...", flush=True)
        scaling_rows, traffic_rows = run_benchmarks(partition_counts, args.runs, args.warmup, args.seed)
        write_csv(scaling_csv, scaling_rows)
        write_csv(traffic_csv, traffic_rows)
        print(f"Saved CSVs to {RESULTS_DIR}", flush=True)

    plot_scalability(read_csv(scaling_csv), PLOTS_DIR / "scalability_time_vs_partitions.png")
    plot_shuffle_traffic(read_csv(traffic_csv), PLOTS_DIR / "shuffle_traffic_by_level.png")
    print(f"Saved plots to {PLOTS_DIR}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
