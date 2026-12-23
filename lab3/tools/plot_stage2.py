"""Generate Stage 2 report charts from results/stage2/sweep.csv."""

import argparse
import csv
from collections import defaultdict
from pathlib import Path

import matplotlib.pyplot as plt


def read_csv(path: Path) -> list[dict[str, str]]:
    with path.open("r", encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def first_overload_point(rows: list[dict[str, str]], y_key: str) -> tuple[float, float] | None:
    for r in sorted(rows, key=lambda item: float(item["rate"])):
        if float(r["answered_pct"]) < 98.0 or float(r["p99ms"]) > 300.0:
            return float(r["rate"]), float(r[y_key])
    return None


def plot_p99(by_label: dict[str, list[dict[str, str]]], out_dir: Path) -> None:
    fig, ax = plt.subplots(figsize=(7.8, 4.6), dpi=150)
    styles = [
        ("blocking_pool200", "Blocking (pool = 200)", "o-", "#d95f02"),
        ("blocking_pool400", "Blocking (pool = 400)", "s-", "#e7298a"),
        ("async", "Async (CompletableFuture)", "^-", "#1b9e77"),
    ]

    ax.axhline(300.0, color="#cc2222", linestyle="--", linewidth=1.3, label="Дедлайн (300 мс)")

    for label, title, fmt, color in styles:
        rows = sorted(by_label.get(label, []), key=lambda item: float(item["rate"]))
        if not rows:
            continue
        xs = [float(r["rate"]) for r in rows]
        ys = [float(r["p99ms"]) for r in rows]
        ax.plot(xs, ys, fmt, color=color, linewidth=2.0, markersize=6, label=title)
        ff = first_overload_point(rows, "p99ms")
        if ff is not None:
            ax.scatter([ff[0]], [ff[1]], s=95, facecolors="none", edgecolors="#cc2222", linewidths=2.0, zorder=5)

    ax.set_title("Этап 2: Задержка p99 от частоты поисков", fontsize=12)
    ax.set_xlabel("Частота поисков (поисков/с)")
    ax.set_ylabel("p99 времени ответа (мс)")
    ax.set_ylim(250, 325)
    ax.grid(True, linestyle=":", alpha=0.6)
    ax.legend(loc="lower right", frameon=True)
    fig.tight_layout()
    fig.savefig(out_dir / "stage2_p99.png")
    plt.close(fig)


def plot_answered(by_label: dict[str, list[dict[str, str]]], out_dir: Path) -> None:
    fig, ax = plt.subplots(figsize=(7.8, 4.6), dpi=150)
    styles = [
        ("blocking_pool200", "Blocking (pool = 200)", "o-", "#d95f02"),
        ("blocking_pool400", "Blocking (pool = 400)", "s-", "#e7298a"),
        ("async", "Async (CompletableFuture)", "^-", "#1b9e77"),
    ]

    ax.axhline(98.0, color="#cc2222", linestyle="--", linewidth=1.3, label="Порог HOLDS (answered ≥ 98%)")

    for label, title, fmt, color in styles:
        rows = sorted(by_label.get(label, []), key=lambda item: float(item["rate"]))
        if not rows:
            continue
        xs = [float(r["rate"]) for r in rows]
        ys = [float(r["answered_pct"]) for r in rows]
        ax.plot(xs, ys, fmt, color=color, linewidth=2.0, markersize=6, label=title)
        ff = first_overload_point(rows, "answered_pct")
        if ff is not None:
            ax.scatter([ff[0]], [ff[1]], s=100, facecolors="none", edgecolors="#cc2222", linewidths=2.0, zorder=5)
            ax.annotate(
                f"fails @ {int(ff[0])}",
                xy=ff,
                xytext=(8, -14),
                textcoords="offset points",
                fontsize=8.5,
                color="#aa1111",
                fontweight="bold",
            )

    ax.set_title("Этап 2: Доля отвеченных ключей (answered%) от частоты поисков", fontsize=12)
    ax.set_xlabel("Частота поисков (поисков/с)")
    ax.set_ylabel("answered% (%)")
    ax.set_ylim(55, 102)
    ax.grid(True, linestyle=":", alpha=0.6)
    ax.legend(loc="lower left", frameon=True)
    fig.tight_layout()
    fig.savefig(out_dir / "stage2_answered.png")
    plt.close(fig)


def plot_blocking_pools(by_label: dict[str, list[dict[str, str]]], out_dir: Path) -> None:
    fig, axes = plt.subplots(1, 2, figsize=(11.6, 4.5), dpi=150)
    styles = [
        ("blocking_pool200", "Blocking (pool = 200)", "o-", "#d95f02"),
        ("blocking_pool400", "Blocking (pool = 400)", "s-", "#e7298a"),
    ]

    # Left panel: answered%
    ax_ans = axes[0]
    ax_ans.axhline(98.0, color="#cc2222", linestyle="--", linewidth=1.2, label="Порог HOLDS (98%)")
    for label, title, fmt, color in styles:
        rows = sorted(by_label.get(label, []), key=lambda item: float(item["rate"]))
        if not rows:
            continue
        xs = [float(r["rate"]) for r in rows]
        ys = [float(r["answered_pct"]) for r in rows]
        ax_ans.plot(xs, ys, fmt, color=color, linewidth=2.0, markersize=6, label=title)
        ff = first_overload_point(rows, "answered_pct")
        if ff is not None:
            ax_ans.scatter([ff[0]], [ff[1]], s=95, facecolors="none", edgecolors="#cc2222", linewidths=2.0, zorder=5)
            ax_ans.annotate(
                f"fails @ {int(ff[0])}",
                xy=ff,
                xytext=(6, -13),
                textcoords="offset points",
                fontsize=8.5,
                color="#aa1111",
                fontweight="bold",
            )
    ax_ans.set_title("answered% при pool = 200 vs pool = 400", fontsize=11)
    ax_ans.set_xlabel("Частота поисков (поисков/с)")
    ax_ans.set_ylabel("answered% (%)")
    ax_ans.set_ylim(70, 102)
    ax_ans.grid(True, linestyle=":", alpha=0.6)
    ax_ans.legend(loc="lower left", frameon=True, fontsize=9)

    # Right panel: p50 and p99
    ax_lat = axes[1]
    ax_lat.axhline(300.0, color="#cc2222", linestyle="--", linewidth=1.2, label="Дедлайн (300 мс)")
    for label, title, fmt, color in styles:
        rows = sorted(by_label.get(label, []), key=lambda item: float(item["rate"]))
        if not rows:
            continue
        xs = [float(r["rate"]) for r in rows]
        p50 = [float(r["p50ms"]) for r in rows]
        p99 = [float(r["p99ms"]) for r in rows]
        ax_lat.plot(xs, p99, fmt, color=color, linewidth=2.0, markersize=6, label=f"{title} — p99")
        ax_lat.plot(xs, p50, fmt.replace("-", ":"), color=color, linewidth=1.6, markersize=5, alpha=0.8, label=f"{title} — p50")
    ax_lat.set_title("Задержки p50 и p99 при pool = 200 vs pool = 400", fontsize=11)
    ax_lat.set_xlabel("Частота поисков (поисков/с)")
    ax_lat.set_ylabel("Время ответа (мс)")
    ax_lat.set_ylim(190, 315)
    ax_lat.grid(True, linestyle=":", alpha=0.6)
    ax_lat.legend(loc="lower right", frameon=True, fontsize=8.5)

    fig.suptitle("Этап 2: Сравнение двух размеров блокирующего пула (2× сдвиг предела)", fontsize=12.5)
    fig.tight_layout()
    fig.savefig(out_dir / "stage2_blocking_pools.png")
    plt.close(fig)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--csv", type=Path, default=Path("results/stage2/sweep.csv"))
    parser.add_argument("--out-dir", type=Path, default=Path("plots"))
    args = parser.parse_args()
    args.out_dir.mkdir(parents=True, exist_ok=True)

    rows = read_csv(args.csv)
    by_label: dict[str, list[dict[str, str]]] = defaultdict(list)
    for r in rows:
        by_label[r["label"]].append(r)

    plot_p99(by_label, args.out_dir)
    plot_answered(by_label, args.out_dir)
    plot_blocking_pools(by_label, args.out_dir)
    print(f"Generated Stage 2 plots in {args.out_dir.resolve()}")


if __name__ == "__main__":
    main()
