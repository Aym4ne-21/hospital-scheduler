# Experiments — quick guide

Experiments compare scheduling algorithms. They use separate generated test data and never replace your hospital's confirmed timetable.

## Run a comparison

1. Connect to the database and open **Experiments**.
2. Select the algorithms to compare.
3. Enter increasing request counts, such as `6,30,75,150`, and a time limit in seconds per run.
4. Click **Run comparison**. Each algorithm runs **20 times with different seeds** at each size, using the same data, starting timetable, fitness weights and stopping limits. Branch and Bound is skipped above 15 requests.
5. Choose a request count above the results table. Click **Export report CSV** for the comparison or **Export runs CSV** for the individual runs.

The weights and algorithm settings come from **Optimization**. The experiment time limit applies equally to all algorithms; a run may finish earlier if it completes or reaches its iteration limit. **Stop** cancels the active comparison and keeps the results completed so far.

## Read the results

| Column | Meaning |
| --- | --- |
| Rank | 1 is best: more valid runs first, then lower average cost. |
| Valid runs | Runs with zero hard-constraint violations, out of the runs attempted. Normally the denominator is 20. |
| Best cost | Lowest timetable cost. |
| Mean cost | Average timetable cost. |
| Std. dev. | How much costs vary; smaller means more consistent results. |
| Mean conflicts | Average number of hard-constraint violations. Zero is the target. |
| Mean time | Average active optimization time in milliseconds. |
| Gap to optimum | Best cost minus a proven optimum. `0` means the optimum was reached. `—` means no certified comparison is available. |

Cost statistics and box plots use valid runs when available; otherwise they use completed runs with conflicts. Always read **Valid runs** alongside cost. Failed runs are listed in the run details and are excluded from cost statistics. The standard deviation uses the sample formula, so it needs at least two results.

Each box plot shows the middle half of the costs, a line at the median and ends at the minimum and maximum. A lower, narrower box is generally better. The optimum reference is attempted on instances of up to 10 requests and is shown only if Branch and Bound proves it within its reference-search limit.

## Tune one parameter

Expand **Parameter tuning (optional)**. Choose an algorithm, a request count and a few comma-separated values. Click **Compare values**.

This tests mutation rate for Genetic/Memetic, cooling rate for Simulated Annealing, tabu tenure for Tabu Search, or restart count for Hill Climbing. Other settings stay unchanged. Each value gets 20 seeds on separate tuning data, using the time limit above. A **Tested setting** column appears to distinguish configurations. Cooling-rate tuning uses geometric cooling.

## Reopen saved results

Completed runs, settings, seeds and fitness histories are saved in the database automatically. Expand **Saved experiments and run details**, enter the experiment code shown after the run and click **Load experiment**. Select a saved run and click **Show saved curve** to view its cost history.

The database statistics use SQL aggregates over **all saved results**; the main comparison prefers valid runs for cost statistics. This can produce different averages when some runs have conflicts. Experiment results remain saved candidates and do not confirm hospital appointments.
