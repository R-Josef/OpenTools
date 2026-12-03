package io.opentools.visualization.tools;

import io.opentools.api.tool.OpenToolException;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolParameter;
import io.opentools.api.tool.ToolRequest;
import io.opentools.core.stats.Statistics;
import io.opentools.visualization.model.GenericPlotData;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared group summary and pairwise comparison logic for replicated-value plots.
 */
final class GroupStatistics {
    static final int MAX_COMPARISONS = 15;
    static final List<String> ERROR_BARS = List.of("SD", "SEM", "CI95", "NONE");
    static final List<String> TESTS = List.of("WELCH_T", "MANN_WHITNEY", "NONE");
    static final List<String> COMPARISONS = List.of("TO_CONTROL", "ALL_PAIRS");
    static final List<String> ADJUSTMENTS = List.of("BH", "BONFERRONI", "NONE");
    static final List<String> ANNOTATIONS = List.of("STARS", "P_VALUE", "NONE");
    static final List<String> COLOR_MODES = List.of("COLOR", "GRAYSCALE");
    static final List<String> GRAYSCALE_PALETTE = List.of(
            "#F2F2F2", "#CFCFCF", "#A6A6A6", "#7A7A7A", "#4F4F4F", "#8C8C8C");

    private GroupStatistics() {
    }

    /**
     * Reads group labels and numeric values, preserving first-appearance order.
     */
    static Map<String, List<Double>> observations(
            PlotToolSupport.PlotTable table, int groupColumn, int valueColumn
    ) {
        Map<String, List<Double>> observations = new LinkedHashMap<>();
        for (int rowIndex = 0; rowIndex < table.rows().size(); rowIndex++) {
            List<String> row = table.rows().get(rowIndex);
            String group = PlotToolSupport.cell(row, groupColumn);
            if (group.isBlank()) {
                throw new OpenToolException("PLOT_GROUP_EMPTY",
                        "Group label is empty on data row " + (rowIndex + 2) + ".",
                        "Fill the group column or select the correct column.");
            }
            double value = PlotToolSupport.number(row, valueColumn);
            if (!Double.isFinite(value)) {
                throw new OpenToolException("PLOT_NUMERIC_VALUE_INVALID",
                        "Non-finite numeric value on data row " + (rowIndex + 2) + ".",
                        "Check the selected value column.");
            }
            observations.computeIfAbsent(group, ignored -> new ArrayList<>()).add(value);
        }
        return observations;
    }

    static List<Double> values(Map<String, List<Double>> observations, String group) {
        return observations.getOrDefault(group, List.of());
    }

    static boolean hasReplicates(List<GroupStats> summaries) {
        return summaries.size() >= 2 && summaries.stream().allMatch(summary -> summary.count() >= 2);
    }

    /**
     * Computes per-group descriptive statistics and the displayed dispersion.
     */
    static List<GroupStats> summarize(
            List<String> groupNames, Map<String, List<Double>> observations, String errorBar
    ) {
        List<GroupStats> summaries = new ArrayList<>();
        for (String group : groupNames) {
            List<Double> values = observations.get(group);
            double[] data = values.stream().mapToDouble(Double::doubleValue).toArray();
            int count = data.length;
            double mean = Statistics.mean(data);
            double sd = Statistics.sampleStandardDeviation(data);
            double sem = count < 2 ? 0 : Statistics.standardError(data);
            double interval = count < 2 ? 0 : Statistics.confidenceIntervalHalfWidth(data, 0.95);
            double halfWidth = switch (errorBar) {
                case "SEM" -> sem;
                case "CI95" -> interval;
                case "NONE" -> 0;
                default -> sd;
            };
            summaries.add(new GroupStats(group, count, mean, sd, sem,
                    mean - interval, mean + interval, halfWidth, List.copyOf(values)));
        }
        return summaries;
    }

    /**
     * Runs the selected pairwise tests with the requested multiple-comparison adjustment.
     */
    static List<PairResult> compare(
            List<String> groupNames,
            Map<String, List<Double>> observations,
            List<GroupStats> summaries,
            String testName,
            String comparison,
            String adjustment,
            double significance
    ) {
        if (testName.equals("NONE") || !hasReplicates(summaries)) {
            return List.of();
        }
        List<int[]> pairs = new ArrayList<>();
        if (comparison.equals("ALL_PAIRS")) {
            for (int left = 0; left < groupNames.size(); left++) {
                for (int right = left + 1; right < groupNames.size(); right++) {
                    pairs.add(new int[]{left, right});
                }
            }
        } else {
            for (int index = 1; index < groupNames.size(); index++) {
                pairs.add(new int[]{0, index});
            }
        }
        if (pairs.size() > MAX_COMPARISONS) {
            throw new OpenToolException("PLOT_COMPARISON_LIMIT",
                    "Too many pairwise comparisons for one figure: " + pairs.size() + ".",
                    "Use comparison=TO_CONTROL or fewer groups.");
        }
        double[] pValues = new double[pairs.size()];
        List<PairResult> results = new ArrayList<>();
        for (int index = 0; index < pairs.size(); index++) {
            int left = pairs.get(index)[0];
            int right = pairs.get(index)[1];
            GroupStats a = summaries.get(left);
            GroupStats b = summaries.get(right);
            double[] valuesA = observations.get(groupNames.get(left)).stream()
                    .mapToDouble(Double::doubleValue).toArray();
            double[] valuesB = observations.get(groupNames.get(right)).stream()
                    .mapToDouble(Double::doubleValue).toArray();
            double statistic;
            double degreesOfFreedom;
            double pValue;
            if (testName.equals("MANN_WHITNEY")) {
                Statistics.RankTest test = Statistics.mannWhitneyUTest(valuesA, valuesB);
                statistic = test.statistic();
                degreesOfFreedom = Double.NaN;
                pValue = test.pValue();
            } else {
                Statistics.TwoSampleTest test = Statistics.welchTTest(valuesA, valuesB);
                statistic = test.statistic();
                degreesOfFreedom = test.degreesOfFreedom();
                pValue = test.pValue();
            }
            pValues[index] = pValue;
            results.add(new PairResult(left, right, groupNames.get(left), groupNames.get(right),
                    a.count(), b.count(), a.mean(), b.mean(), a.mean() - b.mean(),
                    testName, statistic, degreesOfFreedom, pValue, pValue, ""));
        }
        double[] adjusted = switch (adjustment) {
            case "BONFERRONI" -> {
                double[] values = new double[pValues.length];
                for (int index = 0; index < pValues.length; index++) {
                    values[index] = Math.min(1, pValues[index] * pValues.length);
                }
                yield values;
            }
            case "NONE" -> pValues.clone();
            default -> Statistics.benjaminiHochberg(pValues);
        };
        List<PairResult> labeled = new ArrayList<>();
        for (int index = 0; index < results.size(); index++) {
            PairResult raw = results.get(index);
            labeled.add(new PairResult(raw.indexA(), raw.indexB(), raw.groupA(), raw.groupB(),
                    raw.nA(), raw.nB(), raw.meanA(), raw.meanB(), raw.meanDifference(),
                    raw.test(), raw.statistic(), raw.degreesOfFreedom(), raw.pValue(),
                    adjusted[index], label(adjusted[index], significance)));
        }
        return labeled;
    }

    /**
     * Converts tested pairs into plot annotations, optionally keeping significant pairs only.
     */
    static List<GenericPlotData.Comparison> annotations(
            List<PairResult> results, String annotation, boolean onlySignificant, double significance
    ) {
        if (annotation.equals("NONE")) {
            return List.of();
        }
        List<GenericPlotData.Comparison> comparisons = new ArrayList<>();
        for (PairResult result : results) {
            if (onlySignificant && result.adjustedPValue() >= significance) {
                continue;
            }
            comparisons.add(new GenericPlotData.Comparison(
                    result.indexA(), result.indexB(), result.label()));
        }
        return comparisons;
    }

    static String label(double adjustedPValue, double significance) {
        if (adjustedPValue < Math.min(significance, 0.001)) {
            return "***";
        }
        if (adjustedPValue < Math.min(significance, 0.01)) {
            return "**";
        }
        if (adjustedPValue < significance) {
            return "*";
        }
        return "ns";
    }

    static void writeSummary(
            Path path, List<GroupStats> summaries, ToolExecutionContext context
    ) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        for (GroupStats summary : summaries) {
            rows.add(List.of(summary.group(), Integer.toString(summary.count()),
                    format(summary.mean()), format(summary.sd()), format(summary.sem()),
                    format(summary.ciLow()), format(summary.ciHigh()), format(summary.halfWidth())));
        }
        PlotToolSupport.writeProcessed(path,
                List.of("group", "n", "mean", "sd", "sem", "ci95_low", "ci95_high", "error_bar"), rows);
        context.log("Group summary: " + path);
    }

    static void writeComparisons(Path path, List<PairResult> comparisons) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        for (PairResult comparison : comparisons) {
            rows.add(List.of(comparison.groupA(), comparison.groupB(),
                    Integer.toString(comparison.nA()), Integer.toString(comparison.nB()),
                    format(comparison.meanA()), format(comparison.meanB()),
                    format(comparison.meanDifference()), comparison.test(),
                    format(comparison.statistic()),
                    Double.isNaN(comparison.degreesOfFreedom())
                            ? "" : format(comparison.degreesOfFreedom()),
                    format(comparison.pValue()),
                    format(comparison.adjustedPValue()), comparison.label()));
        }
        PlotToolSupport.writeProcessed(path,
                List.of("group_a", "group_b", "n_a", "n_b", "mean_a", "mean_b",
                        "mean_difference", "test", "statistic", "degrees_of_freedom",
                        "p_value", "adjusted_p_value", "label"), rows);
    }

    static String option(ToolRequest request, String id, List<String> allowed, String fallback) {
        String value = request.string(id).trim().toUpperCase(Locale.ROOT);
        return allowed.contains(value) ? value : fallback;
    }

    static String format(double value) {
        return String.format(Locale.ROOT, "%.10g", value);
    }

    static ToolParameter enumeration(
            String id, String title, String description, String defaultValue, List<String> options
    ) {
        return new ToolParameter(id, title, description, ParameterType.ENUM, false,
                defaultValue, options, null, null, false, null);
    }

    record GroupStats(
            String group,
            int count,
            double mean,
            double sd,
            double sem,
            double ciLow,
            double ciHigh,
            double halfWidth,
            List<Double> values
    ) {
    }

    record PairResult(
            int indexA,
            int indexB,
            String groupA,
            String groupB,
            int nA,
            int nB,
            double meanA,
            double meanB,
            double meanDifference,
            String test,
            double statistic,
            double degreesOfFreedom,
            double pValue,
            double adjustedPValue,
            String label
    ) {
    }
}
