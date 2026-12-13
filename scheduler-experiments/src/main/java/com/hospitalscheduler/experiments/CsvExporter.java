package com.hospitalscheduler.experiments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class CsvExporter {

    private CsvExporter() {
    }

    public static String exportRawRuns(List<ExperimentRunner.ExperimentRunRow> rows) {
        Objects.requireNonNull(rows, "Rows cannot be null");
        StringBuilder sb = new StringBuilder();
        sb.append("instance,size,algorithm,config,seed,succeeded,status,stop_reason,")
                .append("hard_violations,soft_cost,feasible,completed_iterations,evaluation_count,")
                .append("active_ms,wall_ms,error\n");

        for (ExperimentRunner.ExperimentRunRow row : rows) {
            sb.append(escape(row.instanceName())).append(',')
                    .append(row.instanceSize()).append(',')
                    .append(escape(row.algorithmId())).append(',')
                    .append(escape(row.configLabel())).append(',')
                    .append(row.seed()).append(',')
                    .append(row.succeeded()).append(',')
                    .append(escape(row.status())).append(',')
                    .append(escape(row.stopReason())).append(',')
                    .append(row.hardViolations()).append(',')
                    .append(formatDouble(row.softCost())).append(',')
                    .append(row.feasible()).append(',')
                    .append(row.completedIterations()).append(',')
                    .append(row.evaluationCount()).append(',')
                    .append(formatDouble(row.activeElapsedMillis())).append(',')
                    .append(formatDouble(row.wallElapsedMillis())).append(',')
                    .append(escape(row.errorMessage()))
                    .append('\n');
        }
        return sb.toString();
    }

    public static String exportSummaries(List<ExperimentRunner.AlgorithmSummary> summaries) {
        Objects.requireNonNull(summaries, "Summaries cannot be null");
        StringBuilder sb = new StringBuilder();
        sb.append("instance,size,rank,algorithm,config,total_runs,succeeded_runs,feasible_runs,feasibility_rate,")
                .append("soft_min,soft_q1,soft_median,soft_q3,soft_max,soft_mean,soft_sample_sd,")
                .append("hard_mean,runtime_mean_ms,gap_abs,gap_rel_pct\n");

        for (ExperimentRunner.AlgorithmSummary s : summaries) {
            StatisticsCalculator.Summary soft = s.softCostSummary();
            StatisticsCalculator.Summary hard = s.hardViolationsSummary();
            StatisticsCalculator.Summary time = s.runtimeMillisSummary();
            StatisticsCalculator.OptimumGap gap = s.bestGap();

            sb.append(escape(s.instanceName())).append(',')
                    .append(s.instanceSize()).append(',')
                    .append(s.rank()).append(',')
                    .append(escape(s.algorithmId())).append(',')
                    .append(escape(s.configLabel())).append(',')
                    .append(s.totalRuns()).append(',')
                    .append(s.succeededRuns()).append(',')
                    .append(s.feasibleRuns()).append(',')
                    .append(formatDouble(s.feasibilityRate())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.min())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.q1())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.median())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.q3())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.max())).append(',')
                    .append(soft == null ? "" : formatDouble(soft.mean())).append(',')
                    .append(soft == null || soft.sampleStdDev().isEmpty() ? "" : formatDouble(soft.sampleStdDev().getAsDouble())).append(',')
                    .append(hard == null ? "" : formatDouble(hard.mean())).append(',')
                    .append(time == null ? "" : formatDouble(time.mean())).append(',')
                    .append(gap == null || !gap.applicable() ? "" : formatDouble(gap.absoluteGap())).append(',')
                    .append(gap == null || !gap.applicable() || gap.relativeGapPercent().isEmpty()
                            ? "" : formatDouble(gap.relativeGapPercent().getAsDouble()))
                    .append('\n');
        }
        return sb.toString();
    }

    public static void writeRawRuns(Path outputPath, List<ExperimentRunner.ExperimentRunRow> rows) throws IOException {
        Files.writeString(outputPath, exportRawRuns(rows), StandardCharsets.UTF_8);
    }

    public static void writeSummaries(Path outputPath, List<ExperimentRunner.AlgorithmSummary> summaries) throws IOException {
        Files.writeString(outputPath, exportSummaries(summaries), StandardCharsets.UTF_8);
    }

    private static String formatDouble(double value) {
        if (!Double.isFinite(value)) {
            return "";
        }
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}