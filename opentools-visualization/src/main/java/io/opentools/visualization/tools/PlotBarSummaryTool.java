package io.opentools.visualization.tools;

import io.opentools.api.tool.AbstractOpenTool;
import io.opentools.api.tool.OpenToolException;
import io.opentools.api.tool.OutputArtifact;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ResultTable;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolParameter;
import io.opentools.api.tool.ToolRequest;
import io.opentools.api.tool.ToolResult;
import io.opentools.api.tool.ValidationResult;
import io.opentools.visualization.model.GenericPlotData;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Draws replicated group values as a mean bar with error bars, individual
 * observations, and pairwise significance brackets.
 */
final class PlotBarSummaryTool extends AbstractOpenTool {
    private static final ToolDescriptor DESCRIPTOR = PlotToolSupport.descriptor(
            "plot.bar-summary",
            "Summary Bar Plot",
            "Summarize replicated group values as mean bars with error bars, individual points, and significance brackets.",
            List.of(
                    ToolParameter.requiredFile("input", "Tidy table",
                            "Delimited table with group and numeric value columns."),
                    ToolParameter.string("groupColumn", "Group column",
                            "Column containing group labels.", "group"),
                    ToolParameter.string("valueColumn", "Value column",
                            "Column containing numeric values.", "value"),
                    GroupStatistics.enumeration("errorBar", "Error bar",
                            "Dispersion drawn on each bar.", "SD", GroupStatistics.ERROR_BARS),
                    ToolParameter.bool("showPoints", "Show data points",
                            "Draw each replicate as a point on its group bar.", true),
                    GroupStatistics.enumeration("test", "Statistical test",
                            "Pairwise test used for significance brackets.",
                            "WELCH_T", GroupStatistics.TESTS),
                    GroupStatistics.enumeration("comparison", "Comparison set",
                            "Which pairs to test when there are three or more groups.",
                            "TO_CONTROL", GroupStatistics.COMPARISONS),
                    GroupStatistics.enumeration("adjustment", "P-value adjustment",
                            "Multiple-comparison correction across tested pairs.",
                            "BH", GroupStatistics.ADJUSTMENTS),
                    GroupStatistics.enumeration("annotation", "Significance label",
                            "Label drawn above each significance bracket.",
                            "STARS", GroupStatistics.ANNOTATIONS),
                    ToolParameter.decimal("significance", "Significance level",
                            "Threshold used to assign stars and count significant comparisons.",
                            0.05, 0.001, 0.5),
                    ToolParameter.bool("onlySignificant", "Only significant comparisons",
                            "Draw brackets only for comparisons below the significance level.", false),
                    GroupStatistics.enumeration("colorMode", "Color mode",
                            "Distinct colors per group, or grayscale fills for black-and-white figures.",
                            "COLOR", GroupStatistics.COLOR_MODES),
                    ToolParameter.integer("barGap", "Bar gap",
                            "Gap between adjacent bars as a percentage of the bar width; the bar fills the rest of the category slot.",
                            50, 0, 200),
                    ToolParameter.bool("showXAxisTitle", "Show X axis title",
                            "Draw the X axis title; a blank title uses the group column name.", true),
                    ToolParameter.string("xLabel", "X axis title",
                            "Leave blank to use the group column name.", "")
            ),
            "OpenTools Summary Bar Plot",
            PlotOutputs.with(OutputPort.optional("comparisons", "Pairwise comparisons",
                    "text/tab-separated-values")),
            720, 640);

    @Override
    public ToolDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public ValidationResult validate(ToolRequest request) {
        return PlotToolSupport.validate(request);
    }

    @Override
    public ToolResult execute(ToolRequest request, ToolExecutionContext context) throws Exception {
        String errorBar = GroupStatistics.option(request, "errorBar", GroupStatistics.ERROR_BARS, "SD");
        String testName = GroupStatistics.option(request, "test", GroupStatistics.TESTS, "WELCH_T");
        String comparison = GroupStatistics.option(
                request, "comparison", GroupStatistics.COMPARISONS, "TO_CONTROL");
        String adjustment = GroupStatistics.option(
                request, "adjustment", GroupStatistics.ADJUSTMENTS, "BH");
        String annotation = GroupStatistics.option(
                request, "annotation", GroupStatistics.ANNOTATIONS, "STARS");
        String colorMode = GroupStatistics.option(
                request, "colorMode", GroupStatistics.COLOR_MODES, "COLOR");
        boolean onlySignificant = request.value("onlySignificant") != null
                && request.bool("onlySignificant");
        double significance = request.value("significance") == null
                ? 0.05
                : PlotToolSupport.number(request.value("significance"));
        if (!(significance > 0 && significance < 1)) {
            throw new OpenToolException("PLOT_SIGNIFICANCE_INVALID",
                    "Significance level must be between 0 and 1.",
                    "Use a value such as 0.05.");
        }
        boolean showPoints = request.value("showPoints") == null || request.bool("showPoints");
        int barGapPercent = request.value("barGap") == null ? 50 : request.integer("barGap");
        barGapPercent = Math.max(0, Math.min(200, barGapPercent));
        // The gap is a fraction of the bar width, so barWidth + gap = slot.
        double barWidthRatio = 1.0 / (1.0 + barGapPercent / 100.0);

        var table = PlotToolSupport.readTable(request.path("input"), null);
        int groupColumn = table.requiredColumn(request.string("groupColumn"));
        int valueColumn = table.requiredColumn(request.string("valueColumn"));
        Map<String, List<Double>> observations =
                GroupStatistics.observations(table, groupColumn, valueColumn);
        List<String> groupNames = List.copyOf(observations.keySet());
        int replicates = observations.values().stream().mapToInt(List::size).min().orElse(0);
        if (!errorBar.equals("NONE") && replicates < 2) {
            throw new OpenToolException("PLOT_REPLICATES",
                    "Error bars need at least two values in every group.",
                    "Add replicates or set errorBar=NONE.");
        }
        if (!testName.equals("NONE") && (groupNames.size() < 2 || replicates < 2)) {
            throw new OpenToolException("PLOT_REPLICATES",
                    "Statistical testing needs at least two groups with two values each.",
                    "Add replicates or set test=NONE.");
        }

        List<GroupStatistics.GroupStats> summaries =
                GroupStatistics.summarize(groupNames, observations, errorBar);
        List<GroupStatistics.PairResult> comparisons = GroupStatistics.compare(
                groupNames, observations, summaries, testName, comparison, adjustment, significance);
        List<GenericPlotData.Comparison> plotComparisons = GroupStatistics.annotations(
                comparisons, annotation, onlySignificant, significance);

        List<Double> xs = new ArrayList<>();
        List<Double> means = new ArrayList<>();
        List<Double> errors = new ArrayList<>();
        List<List<Double>> rawPoints = new ArrayList<>();
        for (int index = 0; index < groupNames.size(); index++) {
            GroupStatistics.GroupStats summary = summaries.get(index);
            xs.add((double) index);
            means.add(summary.mean());
            errors.add(summary.halfWidth());
            rawPoints.add(showPoints ? summary.values() : List.of());
        }
        GenericPlotData.GenericSeries meanSeries = new GenericPlotData.GenericSeries(
                "Mean ± " + (errorBar.equals("NONE") ? "0" : errorBar),
                xs, means, List.of(), errors);
        String groupHeader = table.headers().get(groupColumn);
        String valueHeader = table.headers().get(valueColumn);
        boolean showXAxisTitle = request.value("showXAxisTitle") == null
                || request.bool("showXAxisTitle");
        String xTitle = request.string("xLabel").isBlank()
                ? (groupHeader == null ? "" : groupHeader)
                : request.string("xLabel");
        String yLabel = request.string("valueLabel").isBlank()
                ? (valueHeader == null ? "" : valueHeader)
                : request.string("valueLabel");
        GenericPlotData data = new GenericPlotData("BAR_SUMMARY",
                showXAxisTitle ? xTitle : "", yLabel, groupNames,
                List.of(meanSeries), null, null, rawPoints, plotComparisons, barWidthRatio);
        List<String> palette = colorMode.equals("GRAYSCALE")
                ? GroupStatistics.GRAYSCALE_PALETTE : null;

        Path base = PlotArtifactSupport.basePath(context, request.path("output"), "summary-bar");
        Path summaryPath = Path.of(base + ".stats.tsv");
        Path comparisonsPath = Path.of(base + ".comparisons.tsv");
        if (!request.bool("overwrite") && (Files.exists(summaryPath) || Files.exists(comparisonsPath))) {
            throw new OpenToolException("PLOT_OUTPUT_EXISTS",
                    "One or more summary tables already exist.",
                    "Choose another prefix or enable overwrite.");
        }
        PlotToolSupport.RenderedBase rendered = PlotToolSupport.renderBase(
                this, request, context, data, "summary-bar", request.string("title"), palette, 15);
        List<OutputArtifact> artifacts = new ArrayList<>(rendered.artifacts());

        GroupStatistics.writeSummary(summaryPath, summaries, context);
        GroupStatistics.writeComparisons(comparisonsPath, comparisons);
        artifacts.add(new OutputArtifact(summaryPath, "Group summary",
                "text/tab-separated-values", "data"));
        artifacts.add(new OutputArtifact(comparisonsPath, "Pairwise comparisons",
                "text/tab-separated-values", "comparisons"));

        long significant = comparisons.stream()
                .filter(result -> result.adjustedPValue() < significance).count();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("groups", groupNames.size());
        metrics.put("comparisons", comparisons.size());
        metrics.put("significant", significant);
        metrics.put("annotated", plotComparisons.size());
        metrics.put("errorBar", errorBar);
        metrics.put("test", testName);
        metrics.put("colorMode", colorMode);
        metrics.put("barGap", barGapPercent);
        metrics.put("chart", data.chart());
        metrics.put("exportFormats", rendered.formats());
        context.progress(1.0, descriptor().name() + " completed");
        List<List<String>> tableRows = new ArrayList<>();
        tableRows.add(List.of("Groups", Integer.toString(groupNames.size())));
        tableRows.add(List.of("Error bar", errorBar));
        tableRows.add(List.of("Color mode", colorMode));
        tableRows.add(List.of("Bar gap", barGapPercent + "%"));
        tableRows.add(List.of("Test", testName));
        tableRows.add(List.of("Comparisons", Integer.toString(comparisons.size())));
        tableRows.add(List.of("Annotated", Integer.toString(plotComparisons.size())));
        tableRows.add(List.of("Significant", Long.toString(significant)));
        return new ToolResult(
                descriptor().name() + " completed",
                List.of(groupNames.size()),
                summaries.size() + " groups and " + comparisons.size() + " comparisons rendered.",
                List.of(groupNames.size(), comparisons.size()),
                new ResultTable(List.of("Metric", "Value"), tableRows),
                artifacts,
                metrics
        );
    }
}
