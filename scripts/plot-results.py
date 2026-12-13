#!/usr/bin/env python3
"""Create shareable scientific plots from the application's real CSV exports."""
import csv
import sys
from pathlib import Path
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

root = Path(sys.argv[1])
plt.rcParams.update({'font.size': 10, 'axes.spines.top': False, 'axes.spines.right': False})
colors = ['#006b5b', '#0055cc', '#60758d', '#b36926', '#7548a0', '#ca4960', '#2b8296']
raw = root / 'runs.csv'
if raw.exists():
    rows = list(csv.DictReader(raw.open()))
    sizes = sorted({int(r['size']) for r in rows})
    fig, axes = plt.subplots(len(sizes), 2, figsize=(14, 3.6 * len(sizes)), squeeze=False)
    for i, size in enumerate(sizes):
        selected = [r for r in rows if int(r['size']) == size]
        ids = sorted({r['algorithm'] for r in selected})
        groups = [[r for r in selected if r['algorithm'] == algo] for algo in ids]
        axes[i, 0].boxplot([[float(r['soft_cost']) for r in group if r['succeeded'] == 'true'] for group in groups], tick_labels=ids)
        axes[i, 0].set(title=f'{size} requests · soft cost (all completed runs)', ylabel='Soft cost; lower is better')
        axes[i, 1].bar(ids, [sum(r['feasible'] == 'true' for r in group) / len(group) for group in groups], color=colors[:len(ids)])
        axes[i, 1].set(title=f'{size} requests · feasible schedules', ylabel='Fraction with zero hard violations', ylim=(0, 1.05))
        for ax in axes[i]:
            ax.tick_params(axis='x', labelrotation=25)
            ax.grid(axis='y', alpha=.2)
    fig.suptitle('Hospital scheduling · 20 seeds per algorithm and size\nFeasibility takes priority over soft cost', fontsize=14)
    fig.tight_layout(rect=(0, 0, 1, .96))
    fig.savefig(root / 'comparison.png', dpi=160)
    fig.savefig(root / 'comparison.svg')
    plt.close(fig)
history = root / 'history.csv'
if history.exists():
    rows = list(csv.DictReader(history.open()))
    instances = list(dict.fromkeys(r['instance'] for r in rows))
    fig, axes = plt.subplots(len(instances), 2, figsize=(12, 3.5 * len(instances)), squeeze=False)
    for i, instance in enumerate(instances):
        selected = [r for r in rows if r['instance'] == instance]
        for algo in dict.fromkeys(r['algorithm'] for r in selected):
            group = [r for r in selected if r['algorithm'] == algo]
            xs = [int(r['point']) for r in group]
            axes[i, 0].plot(xs, [int(r['hard_violations']) for r in group], label=algo)
            axes[i, 1].plot(xs, [float(r['soft_cost']) for r in group], label=algo)
        for j, label in enumerate(['Hard violations', 'Soft cost']):
            axes[i, j].set(title=f'{instance} · {label}', xlabel='Progress sample', ylabel=label)
            axes[i, j].legend(fontsize=8)
            axes[i, j].grid(alpha=.2)
    fig.tight_layout()
    fig.savefig(root / 'convergence.png', dpi=160)
    fig.savefig(root / 'convergence.svg')
