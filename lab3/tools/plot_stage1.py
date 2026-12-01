"""Generate Stage 1 report charts from CSV files produced by Stage1Main --bench."""

import argparse
import csv
from collections import defaultdict
from pathlib import Path

import matplotlib.pyplot as plt
import numpy as np


def read_csv(path: Path) -> list[dict[str, str]]:
    with path.open("r", encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def plot_scaling(rows: list[dict[str, str]], out_dir: Path) -> None:
    by_query: dict[str, dict[str, list[tuple[int, float]]]] = defaultdict(lambda: defaultdict(list))
    seq_ms: dict[str, float] = {}
    for r in rows:
        q = r["query"]
        mode = r["mode"]
        t = int(r["threads"])
        sp = float(r["speedup"])
        seq_ms[q] = float(r["seq_ms"])
        by_query[q][mode].append((t, sp))

    mode_styles = {
        "static": ("Static threads (уровень 1)", "o-", "#d95f02"),
        "pool": ("Fixed ThreadPool (2 уровня)", "s-", "#1b9e77"),
        "forkjoin": ("ForkJoinPool (2 уровня)", "^-", "#7570b3"),
    }

    for q, modes in by_query.items():
        fig, ax = plt.subplots(figsize=(7.2, 4.4), dpi=150)
        all_t = sorted({t for pts in modes.values() for t, _ in pts})
        ax.plot(all_t, all_t, "--", color="#888888", linewidth=1.2, label="Идеальное ускорение (y = x)")

        max_y = 1.0
        for mode in ("static", "pool", "forkjoin"):
            if mode not in modes:
                continue
            pts = sorted(modes[mode])
            xs = [p[0] for p in pts]
            ys = [p[1] for p in pts]
            max_y = max(max_y, max(ys))
            label, fmt, color = mode_styles[mode]
            ax.plot(xs, ys, fmt, color=color, linewidth=2.0, markersize=6, label=label)

        ax.set_title(f"Ускорение от числа потоков — {q} (seq = {seq_ms[q]:.2f} мс)", fontsize=12)
        ax.set_xlabel("Число потоков")
        ax.set_ylabel("Ускорение относительно seq (×)")
        ax.set_xticks(all_t)
        ax.set_ylim(0, max(max_y * 1.25, max(all_t) * 0.55))
        ax.grid(True, linestyle=":", alpha=0.6)
        ax.legend(loc="upper left", frameon=True)
        fig.tight_layout()
        fig.savefig(out_dir / f"stage1_scaling_{q.lower()}.png")
        plt.close(fig)


def plot_threshold(rows: list[dict[str, str]], out_dir: Path) -> None:
    by_query: dict[str, dict[str, list[tuple[int, float]]]] = defaultdict(lambda: defaultdict(list))
    threads = int(rows[0]["threads"]) if rows else 0
    for r in rows:
        by_query[r["query"]][r["mode"]].append((int(r["threshold"]), float(r["median_ms"])))

    mode_styles = {
        "pool": ("Fixed ThreadPool", "s-", "#1b9e77"),
        "forkjoin": ("ForkJoinPool", "^-", "#7570b3"),
    }

    for q, modes in by_query.items():
        fig, ax = plt.subplots(figsize=(7.2, 4.4), dpi=150)
        for mode in ("forkjoin", "pool"):
            if mode not in modes:
                continue
            pts = sorted(modes[mode])
            xs = [p[0] for p in pts]
            ys = [p[1] for p in pts]
            label, fmt, color = mode_styles[mode]
            ax.plot(xs, ys, fmt, color=color, linewidth=2.0, markersize=6, label=label)

        ax.set_xscale("log", base=2)
        all_x = sorted({p[0] for pts in modes.values() for p in pts})
        def fmt_thr(v: int) -> str:
            if v >= 1_048_576:
                return f"{v // 1_048_576}M"
            if v >= 1024:
                return f"{v // 1024}K"
            return str(v)
        ax.set_xticks(all_x)
        ax.set_xticklabels([fmt_thr(v) for v in all_x])
        ax.set_title(f"Время запроса от порога деления — {q} (P = {threads} потоков)", fontsize=12)
        ax.set_xlabel("Порог деления / размер задачи (число 2-х рейсов, лог. шкала)")
        ax.set_ylabel("Медианное время запроса (мс)")
        ax.grid(True, which="both", linestyle=":", alpha=0.6)
        ax.legend(loc="upper left", frameon=True)
        fig.tight_layout()
        fig.savefig(out_dir / f"stage1_threshold_{q.lower()}.png")
        plt.close(fig)


def plot_threads(rows: list[dict[str, str]], out_dir: Path) -> None:
    by_query: dict[str, dict[str, list[dict[str, str]]]] = defaultdict(lambda: defaultdict(list))
    for r in rows:
        by_query[r["query"]][r["mode"]].append(r)

    for q, modes in by_query.items():
        left_mode = "static"
        right_mode = "pool" if "pool" in modes else "forkjoin"
        if left_mode not in modes or right_mode not in modes:
            continue

        all_vals = [float(it["work_ms"]) for m in (left_mode, right_mode) for it in modes[m]]
        y_top = max(all_vals) * 1.24 if all_vals else 1.0

        fig, axes = plt.subplots(1, 2, figsize=(11.5, 4.5), dpi=150, sharey=True)
        right_title = (
            "Быстрая версия: Fixed ThreadPool (2-уровневое деление)"
            if right_mode == "pool"
            else "Быстрая версия: ForkJoinPool (2-уровневое деление)"
        )
        right_color = "#1b9e77" if right_mode == "pool" else "#7570b3"
        panels = [
            (axes[0], left_mode, "Простая версия: Static threads (деление по 1-му плечу)", "#d95f02"),
            (axes[1], right_mode, right_title, right_color),
        ]

        for ax, mode, title, color in panels:
            items = modes[mode]
            labels = [it["thread"].split("-")[-1] for it in items]
            work_ms = [float(it["work_ms"]) for it in items]
            xs = np.arange(len(labels))
            bars = ax.bar(xs, work_ms, color=color, alpha=0.85, edgecolor="#333333", linewidth=0.6)
            ax.set_title(title, fontsize=10.5)
            ax.set_xlabel("Индекс потока")
            ax.set_xticks(xs)
            ax.set_xticklabels(labels)
            ax.set_ylim(0, y_top)
            ax.grid(True, axis="y", linestyle=":", alpha=0.6)
            mean_v = np.mean(work_ms) if work_ms else 0.0
            ax.axhline(mean_v, color="#333333", linestyle="--", linewidth=1.1, label=f"Среднее = {mean_v:.2f} мс")
            ax.legend(loc="upper right", fontsize=9, frameon=True)
            for b, v in zip(bars, work_ms):
                ax.text(b.get_x() + b.get_width() / 2, v + y_top * 0.012, f"{v:.1f}", ha="center", va="bottom", fontsize=7.5)

        axes[0].set_ylabel("Время работы потока (мс)")
        fig.suptitle(f"Распределение работы по потокам — {q}", fontsize=12.5)
        fig.tight_layout()
        fig.savefig(out_dir / f"stage1_threads_{q.lower()}.png")
        plt.close(fig)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--csv-dir", type=Path, default=Path("results/stage1"))
    parser.add_argument("--out-dir", type=Path, default=Path("plots"))
    args = parser.parse_args()
    args.out_dir.mkdir(parents=True, exist_ok=True)

    plot_scaling(read_csv(args.csv_dir / "scaling.csv"), args.out_dir)
    plot_threshold(read_csv(args.csv_dir / "threshold.csv"), args.out_dir)
    plot_threads(read_csv(args.csv_dir / "threads.csv"), args.out_dir)
    print(f"Generated Stage 1 plots in {args.out_dir.resolve()}")


if __name__ == "__main__":
    main()
