package io.opentools.analysis.expression;

import io.opentools.api.tool.AbstractOpenTool;
import io.opentools.api.tool.OpenToolException;
import io.opentools.api.tool.OutputArtifact;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ResultTable;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolParameter;
import io.opentools.api.tool.ToolRequest;
import io.opentools.api.tool.ToolResult;
import io.opentools.api.tool.ValidationResult;
import io.opentools.core.stats.Statistics;
import io.opentools.formats.FormatToolSupport;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ExpressionDifferentialTool extends AbstractOpenTool {
    private static final ToolDescriptor DESCRIPTOR = new ToolDescriptor(
            "expression.differential",
            "Differential Expression Test",
            "Compare two sample groups with Welch t-test or Mann-Whitney U and BH-adjusted p-values.",
            "Expression",
            List.of("differential expression", "Welch t-test", "Mann-Whitney", "差异表达", "差异检验"),
            List.of("Expression matrix", "Sample groups"),
            List.of("TSV"),
            "1.0.0",
            List.of(
                    ToolParameter.requiredFile("input", "Expression matrix",
                            "Genes in the first column and samples in the header."),
                    ToolParameter.requiredFile("groups", "Sample groups",
                            "Two-column sample/group file with exactly two groups."),
                    new ToolParameter("test", "Statistical test",
                            "Two-group test to run.", ParameterType.ENUM,
                            false, "WELCH_T", List.of("WELCH_T", "MANN_WHITNEY", "ANOVA"),
                            null, null, false, null),
                    new ToolParameter("delimiter", "Delimiter", "Matrix delimiter.", ParameterType.ENUM,
                            false, "AUTO", List.of("AUTO", "TAB", "COMMA", "SEMICOLON"), null, null, false, null),
                    ToolParameter.bool("log2", "Log2 transform values",
                            "Apply log2(x+1) before testing.", false),
                    new ToolParameter("adjustment", "P-value adjustment",
                            "Multiple-testing correction.", ParameterType.ENUM,
                            false, "BH", List.of("BH", "NONE"), null, null, false, null),
                    ToolParameter.optionalOutputFile("output", "Output TSV",
                            "Leave blank to save in the run directory."),
                    ToolParameter.bool("overwrite", "Overwrite output",
                            "Allow replacing an existing output.", false)
            ),
            List.of(OutputPort.primary("out", "Differential expression results", "text/tab-separated-values")));

    @Override
    public ToolDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public ValidationResult validate(ToolRequest request) {
        return validateParameters(request)
                .merge(FormatToolSupport.validateOutput(request, request.path("input")));
    }

    @Override
    public ToolResult execute(ToolRequest request, ToolExecutionContext context) throws Exception {
        ExpressionMatrix matrix = new ExpressionMatrixParser().parse(
                request.path("input"), request.string("delimiter"), "ERROR", false);
        Map<String, String> groups = readGroups(request.path("groups"));
        List<String> groupNames = groups.values().stream().distinct().toList();
        String test = request.string("test");
        boolean anova = test.equals("ANOVA");
        if (groupNames.size() < 2 || (!anova && groupNames.size() != 2)) {
            throw new OpenToolException(
                    "DIFFERENTIAL_GROUPS",
                    anova
                            ? "ANOVA requires at least two sample groups."
                            : "Exactly two sample groups are required, found " + groupNames.size() + ".",
                    anova
                            ? "Provide at least two groups in the sample/group file."
                            : "Provide a two-column sample/group file with two groups."
            );
        }
        String groupA = groupNames.get(0);
        String groupB = groupNames.get(1);
        List<Integer> samplesA = sampleIndexes(matrix, groups, groupA);
        List<Integer> samplesB = sampleIndexes(matrix, groups, groupB);
        if (samplesA.size() < 2 || samplesB.size() < 2) {
            throw new OpenToolException(
                    "DIFFERENTIAL_REPLICATES",
                    "Each group needs at least two samples.",
                    "Add biological replicates or use a descriptive summary instead."
            );
        }
        List<List<Integer>> anovaSamples = new ArrayList<>();
        if (anova) {
            for (String group : groupNames) {
                List<Integer> samples = sampleIndexes(matrix, groups, group);
                if (samples.size() < 2) {
                    throw new OpenToolException(
                            "DIFFERENTIAL_REPLICATES",
                            "Each ANOVA group needs at least two samples.",
                            "Add biological replicates or use a descriptive summary instead."
                    );
                }
                anovaSamples.add(samples);
            }
        }
        boolean log2 = request.bool("log2");
        List<GeneResult> results = new ArrayList<>();
        Map<String, String> groupMeans = new LinkedHashMap<>();
        for (int row = 0; row < matrix.rowNames().size(); row++) {
            context.cancellationToken().throwIfCancelled();
            if (anova) {
                List<double[]> groupsData = new ArrayList<>();
                StringBuilder means = new StringBuilder();
                for (int index = 0; index < anovaSamples.size(); index++) {
                    double[] values = values(matrix, row, anovaSamples.get(index), log2);
                    groupsData.add(values);
                    if (index > 0) means.append(';');
                    means.append(groupNames.get(index)).append('=')
                            .append(format(Statistics.mean(values)));
                }
                groupMeans.put(matrix.rowNames().get(row), means.toString());
                results.add(anova(matrix.rowNames().get(row), groupsData));
            } else {
                double[] a = values(matrix, row, samplesA, log2);
                double[] b = values(matrix, row, samplesB, log2);
                GeneResult result = test.equals("MANN_WHITNEY")
                        ? mannWhitney(matrix.rowNames().get(row), a, b)
                        : welchT(matrix.rowNames().get(row), a, b);
                results.add(result);
                groupMeans.put(matrix.rowNames().get(row), "");
            }
        }
        boolean bh = request.string("adjustment").equals("BH");
        if (bh) {
            applyBenjaminiHochberg(results);
        }
        Path output = FormatToolSupport.outputPath(request, context, "differential-expression.tsv");
        FormatToolSupport.writeAtomically(output, writer -> {
            writer.write("gene\tgroup_a\tgroup_b\tn_a\tn_b\tmean_a\tmean_b"
                    + "\tlog2_fold_change\tstatistic\tp_value\tadjusted_p_value\ttest\tgroup_means\n");
            for (GeneResult result : results) {
                writer.write(result.gene() + "\t"
                        + (anova ? "" : groupA) + "\t"
                        + (anova ? "" : groupB) + "\t"
                        + (anova ? "" : Integer.toString(result.nA())) + "\t"
                        + (anova ? "" : Integer.toString(result.nB())) + "\t"
                        + (anova ? "" : format(result.meanA())) + "\t"
                        + (anova ? "" : format(result.meanB())) + "\t"
                        + format(result.log2FoldChange()) + "\t" + format(result.statistic()) + "\t"
                        + format(result.pValue()) + "\t" + format(result.adjustedPValue()) + "\t"
                        + test + "\t" + groupMeans.getOrDefault(result.gene(), "") + "\n");
            }
        });
        long significant = results.stream().filter(result -> result.adjustedPValue() < 0.05).count();
        context.progress(1.0, "Differential expression completed");
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("genes", results.size());
        metrics.put("groupA", groupA);
        metrics.put("groupB", groupB);
        metrics.put("groupCount", groupNames.size());
        metrics.put("test", test);
        metrics.put("significant", significant);
        return new ToolResult(
                anova
                        ? "Tested " + results.size() + " genes across " + groupNames.size() + " groups"
                        : "Tested " + results.size() + " genes between " + groupA + " and " + groupB,
                List.of(results.size()),
                significant + " genes with adjusted p < 0.05.",
                List.of(significant),
                new ResultTable(List.of("Metric", "Value"), List.of(
                        List.of("Genes", Integer.toString(results.size())),
                        List.of("Group A", groupA),
                        List.of("Group B", groupB),
                        List.of("Test", test),
                        List.of("Adjusted p < 0.05", Long.toString(significant))
                )),
                List.of(new OutputArtifact(output, "Differential expression results",
                        "text/tab-separated-values")),
                metrics
        );
    }

    private static List<Integer> sampleIndexes(
            ExpressionMatrix matrix,
            Map<String, String> groups,
            String group
    ) {
        List<Integer> indexes = new ArrayList<>();
        for (int index = 0; index < matrix.columnNames().size(); index++) {
            if (group.equals(groups.get(matrix.columnNames().get(index)))) {
                indexes.add(index);
            }
        }
        return indexes;
    }

    private static double[] values(ExpressionMatrix matrix, int row, List<Integer> samples, boolean log2) {
        double[] values = new double[samples.size()];
        for (int index = 0; index < samples.size(); index++) {
            double value = matrix.value(row, samples.get(index));
            values[index] = log2 ? Math.log(value + 1) / Math.log(2) : value;
        }
        return values;
    }

    private static GeneResult anova(String gene, List<double[]> groups) {
        int total = groups.stream().mapToInt(values -> values.length).sum();
        double grandMean = 0;
        double minimum = Double.POSITIVE_INFINITY;
        double maximum = Double.NEGATIVE_INFINITY;
        for (double[] values : groups) {
            double mean = Statistics.mean(values);
            grandMean += mean * values.length;
            minimum = Math.min(minimum, mean);
            maximum = Math.max(maximum, mean);
        }
        grandMean /= total;
        Statistics.AnovaResult result = Statistics.oneWayAnova(groups);
        return new GeneResult(gene, total, 0, grandMean, 0, maximum - minimum,
                result.statistic(), result.pValue(), result.pValue());
    }

    private static GeneResult welchT(String gene, double[] a, double[] b) {
        double meanA = Statistics.mean(a);
        double meanB = Statistics.mean(b);
        Statistics.TwoSampleTest test = Statistics.welchTTest(a, b);
        return new GeneResult(gene, a.length, b.length, meanA, meanB, meanA - meanB,
                test.statistic(), test.pValue(), test.pValue());
    }

    private static GeneResult mannWhitney(String gene, double[] a, double[] b) {
        Statistics.RankTest test = Statistics.mannWhitneyUTest(a, b);
        return new GeneResult(gene, a.length, b.length, Statistics.mean(a), Statistics.mean(b),
                Statistics.mean(a) - Statistics.mean(b), test.statistic(), test.pValue(), test.pValue());
    }

    private static void applyBenjaminiHochberg(List<GeneResult> results) {
        double[] pValues = new double[results.size()];
        for (int index = 0; index < results.size(); index++) {
            pValues[index] = results.get(index).pValue();
        }
        double[] adjusted = Statistics.benjaminiHochberg(pValues);
        for (int index = 0; index < results.size(); index++) {
            GeneResult result = results.get(index);
            results.set(index, new GeneResult(
                    result.gene(), result.nA(), result.nB(), result.meanA(), result.meanB(),
                    result.log2FoldChange(), result.statistic(), result.pValue(), adjusted[index]
            ));
        }
    }

    private static Map<String, String> readGroups(Path path) throws Exception {
        Map<String, String> groups = new LinkedHashMap<>();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] fields = line.trim().split("[\t,;]+");
                if (fields.length >= 2 && !fields[0].equalsIgnoreCase("sample")) {
                    groups.put(fields[0], fields[1]);
                }
            }
        }
        return groups;
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.10g", value);
    }

    private record GeneResult(
            String gene,
            int nA,
            int nB,
            double meanA,
            double meanB,
            double log2FoldChange,
            double statistic,
            double pValue,
            double adjustedPValue
    ) {
    }
}
