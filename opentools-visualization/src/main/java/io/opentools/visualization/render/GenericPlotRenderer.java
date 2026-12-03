package io.opentools.visualization.render;

import io.opentools.visualization.model.GenericPlotData;
import io.opentools.visualization.model.PlotSpec;
import io.opentools.visualization.scene.PlotScene;
import io.opentools.visualization.scene.PlotSceneBuilder;
import io.opentools.visualization.scene.ScenePoint;
import io.opentools.visualization.scene.SceneText;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class GenericPlotRenderer {
    private GenericPlotRenderer() {
    }

    public static PlotScene render(PlotSpec spec, GenericPlotData data) {
        int width = spec.export().width();
        int height = spec.export().height();
        double fontSize = spec.style().baseFontSize();
        PlotSceneBuilder scene = new PlotSceneBuilder(width, height, spec.style().backgroundColor());
        String chart = data.chart();
        boolean summary = "BAR_SUMMARY".equals(chart);
        boolean distribution = "BOX".equals(chart) || "VIOLIN".equals(chart);
        boolean prism = summary || distribution;
        drawTitle(scene, spec, fontSize, width, prism);
        if ("CIRCOS".equals(chart)) {
            drawCircos(scene, spec, data, width, height, fontSize);
            return scene.build();
        }
        if ("SYNTENY".equals(chart)) {
            drawSynteny(scene, spec, data, width, height, fontSize);
            return scene.build();
        }
        double left = prism ? 78 : 82;
        double right = prism ? 30 : 32;
        double top = spec.title().isBlank() ? (prism ? 42 : 38) : (prism ? 86 : 88);
        double plotWidth = width - left - right;
        CategoryLabels categoryLabels = categoryLabels(spec, data, fontSize, plotWidth);
        double bottom = Math.max(prism ? 96 : 82, categoryLabels.bottomInset());
        double plotHeight = height - top - bottom;

        Bounds bounds = bounds(data);
        if (bounds.maxY <= bounds.minY) {
            bounds = new Bounds(bounds.minX, bounds.maxX + 1, bounds.minY, bounds.minY + 1);
        }
        if (bounds.maxX <= bounds.minX) {
            bounds = new Bounds(bounds.minX, bounds.minX + 1, bounds.minY, bounds.maxY);
        }
        if (prism) {
            bounds = summaryAxis(data, bounds, plotHeight);
        }
        String axisColor = spec.style().foregroundColor();
        scene.line(left, top, left, top + plotHeight, axisColor, prism ? 1.5 : 1.2);
        scene.line(left, top + plotHeight, left + plotWidth, top + plotHeight, axisColor, prism ? 1.5 : 1.2);
        if (prism) {
            drawSummaryYAxis(scene, spec, bounds, left, top, plotHeight, fontSize);
        } else {
            for (int tick = 0; tick <= 5; tick++) {
                double y = top + plotHeight - tick * plotHeight / 5.0;
                double value = bounds.minY + tick * (bounds.maxY - bounds.minY) / 5.0;
                scene.line(left, y, left + plotWidth, y, "#E8ECEF", 0.7);
                scene.text(left - 8, y + 4, String.format(Locale.ROOT, "%.4g", value),
                        spec.style().mutedColor(), fontSize - 2, false, SceneText.TextAnchor.RIGHT, 0, "");
            }
        }
        switch (chart) {
            case "LINE" -> drawLines(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "BUBBLE" -> drawBubbles(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "BAR" -> drawBars(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "STACKED_BAR" -> drawStackedBars(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "BOX" -> drawBoxes(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "VIOLIN" -> drawViolins(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "BAR_SUMMARY" -> drawSummaryBars(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            case "SEGMENTS" -> drawSegments(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
            default -> drawScatter(scene, spec, data, left, top, plotWidth, plotHeight, bounds);
        }
        if (distribution && !data.comparisons().isEmpty()) {
            int bracketCategories = Math.max(1, data.categories().size());
            drawComparisonBrackets(scene, spec, data, left, top, plotHeight, bounds,
                    bracketCategories, plotWidth / bracketCategories);
        }
        drawXAxisTicks(scene, spec, data, left, top, plotWidth, plotHeight, fontSize, bounds);
        drawCategoryLabels(scene, spec, data, left, top, plotWidth, plotHeight, categoryLabels);
        drawAxisLabels(scene, spec, data, left, top, plotWidth, plotHeight, fontSize,
                categoryLabels, prism);
        if (!prism) {
            drawLegend(scene, spec, data, left, top, plotWidth, fontSize);
        }
        return scene.build();
    }

    private static void drawCircos(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            int width, int height, double fontSize
    ) {
        double cx = width / 2.0;
        double cy = height / 2.0 + 16;
        double radius = Math.min(width, height) * 0.34;
        scene.circle(cx, cy, radius, spec.style().backgroundColor(),
                spec.style().mutedColor(), 1.0, 1, "");

        Map<String, List<Integer>> bySequence = new LinkedHashMap<>();
        Set<String> sequences = new LinkedHashSet<>(data.categories());
        for (int index = 0; index < data.series().size(); index++) {
            String name = data.series().get(index).name();
            String sequence = sequenceOf(name, sequences);
            sequences.add(sequence);
            bySequence.computeIfAbsent(sequence, ignored -> new ArrayList<>()).add(index);
        }
        if (sequences.isEmpty()) {
            return;
        }
        Map<String, Double> lengths = new LinkedHashMap<>();
        for (String sequence : sequences) {
            double maximum = 1;
            for (int seriesIndex : bySequence.getOrDefault(sequence, List.of())) {
                GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
                for (double value : series.y()) {
                    maximum = Math.max(maximum, value);
                }
                for (double value : series.x()) {
                    maximum = Math.max(maximum, value);
                }
            }
            lengths.put(sequence, maximum);
        }
        double gap = sequences.size() > 1 ? 0.035 : 0;
        double available = Math.PI * 2 - gap * sequences.size();
        double total = lengths.values().stream().mapToDouble(Double::doubleValue).sum();
        double angle = -Math.PI / 2 + gap / 2.0;
        int sequenceIndex = 0;
        int featureCount = 0;
        for (String sequence : sequences) {
            double span = available * lengths.get(sequence) / Math.max(1, total);
            double end = angle + span;
            String ringColor = color(spec, sequenceIndex);
            scene.polygon(annularSector(cx, cy, radius - 10, radius, angle, end),
                    ringColor, "", 0,
                    sequence + " (" + format(lengths.get(sequence)) + " bp)");
            double middle = (angle + end) / 2.0;
            scene.text(cx + Math.cos(middle) * (radius + 26),
                    cy + Math.sin(middle) * (radius + 26),
                    sequence, ringColor, fontSize - 1, true,
                    SceneText.TextAnchor.CENTER, 0, sequence);
            for (int seriesIndex : bySequence.getOrDefault(sequence, List.of())) {
                GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
                String feature = labelOf(series.name(), sequence);
                String featureColor = color(spec, sequenceIndex + seriesIndex + 1);
                for (int point = 0; point < series.x().size(); point++) {
                    double from = Math.max(0, Math.min(series.x().get(point), series.y().get(point)));
                    double to = Math.max(series.x().get(point), series.y().get(point));
                    double featureStart = angle + span * from / Math.max(1, lengths.get(sequence));
                    double featureEnd = angle + span * to / Math.max(1, lengths.get(sequence));
                    if (featureEnd - featureStart < 0.001) {
                        featureEnd = featureStart + 0.006;
                    }
                    scene.polygon(annularSector(cx, cy, radius - 34, radius - 14, featureStart, featureEnd),
                            featureColor, "", 0,
                            sequence + " " + feature + " " + format(from) + "-" + format(to));
                    if (featureEnd - featureStart > 0.09) {
                        double featureMiddle = (featureStart + featureEnd) / 2.0;
                        scene.text(cx + Math.cos(featureMiddle) * (radius - 42),
                                cy + Math.sin(featureMiddle) * (radius - 42),
                                feature, spec.style().mutedColor(), fontSize - 2, false,
                                SceneText.TextAnchor.CENTER,
                                Math.toDegrees(featureMiddle) + 90,
                                sequence + " " + feature);
                    }
                    featureCount++;
                }
            }
            angle = end + gap;
            sequenceIndex++;
        }
        scene.text(cx, cy - 4, sequences.size() + " sequences", spec.style().foregroundColor(),
                fontSize + 1, true, SceneText.TextAnchor.CENTER, 0, "");
        scene.text(cx, cy + 16, featureCount + " features", spec.style().mutedColor(),
                fontSize - 1, false, SceneText.TextAnchor.CENTER, 0, "");
    }

    private static void drawSynteny(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            int width, int height, double fontSize
    ) {
        double cx = width / 2.0;
        double cy = height / 2.0 + 10;
        double radius = Math.min(width, height) * 0.35;
        List<String> genomes = new ArrayList<>(data.categories());
        if (genomes.isEmpty()) {
            for (GenericPlotData.GenericSeries series : data.series()) {
                String[] parts = series.name().split(String.valueOf((char) 31), 3);
                if (parts.length >= 3) {
                    if (!genomes.contains(parts[1])) genomes.add(parts[1]);
                    if (!genomes.contains(parts[2])) genomes.add(parts[2]);
                }
            }
        }
        if (genomes.isEmpty()) {
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String genome : genomes) {
            counts.put(genome, 1);
        }
        for (GenericPlotData.GenericSeries series : data.series()) {
            String[] parts = series.name().split(String.valueOf((char) 31), 3);
            if (parts.length < 3) continue;
            for (int i = 0; i < series.x().size(); i++) {
                counts.merge(parts[1], (int) Math.ceil(series.x().get(i)) + 1, Math::max);
                counts.merge(parts[2], (int) Math.ceil(series.y().get(i)) + 1, Math::max);
            }
        }
        double gap = genomes.size() > 1 ? 0.035 : 0;
        double available = Math.PI * 2 - gap * genomes.size();
        double total = counts.values().stream().mapToInt(Integer::intValue).sum();
        Map<String, Double> starts = new LinkedHashMap<>();
        Map<String, Double> spans = new LinkedHashMap<>();
        double angle = -Math.PI / 2 + gap / 2.0;
        int genomeIndex = 0;
        for (String genome : genomes) {
            double span = available * counts.get(genome) / Math.max(1, total);
            starts.put(genome, angle);
            spans.put(genome, span);
            String color = color(spec, genomeIndex);
            scene.polygon(annularSector(cx, cy, radius - 14, radius, angle, angle + span),
                    color, "", 0, genome + " (" + counts.get(genome) + " genes)");
            double middle = angle + span / 2.0;
            scene.text(cx + Math.cos(middle) * (radius + 26),
                    cy + Math.sin(middle) * (radius + 26),
                    genome, color, fontSize - 1, true,
                    SceneText.TextAnchor.CENTER, 0, genome);
            angle += span + gap;
            genomeIndex++;
        }
        int links = 0;
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            String[] parts = series.name().split(String.valueOf((char) 31), 3);
            if (parts.length < 3 || !starts.containsKey(parts[1]) || !starts.containsKey(parts[2])) {
                continue;
            }
            String color = color(spec, seriesIndex + 1);
            for (int point = 0; point < series.x().size(); point++) {
                double angleA = starts.get(parts[1])
                        + spans.get(parts[1]) * Math.max(0, series.x().get(point))
                        / Math.max(1, counts.get(parts[1]));
                double angleB = starts.get(parts[2])
                        + spans.get(parts[2]) * Math.max(0, series.y().get(point))
                        / Math.max(1, counts.get(parts[2]));
                double ax = cx + Math.cos(angleA) * (radius - 16);
                double ay = cy + Math.sin(angleA) * (radius - 16);
                double bx = cx + Math.cos(angleB) * (radius - 16);
                double by = cy + Math.sin(angleB) * (radius - 16);
                double previousX = ax;
                double previousY = ay;
                for (int step = 1; step <= 24; step++) {
                    double t = step / 24.0;
                    double one = 1 - t;
                    double x = one * one * ax + 2 * one * t * cx + t * t * bx;
                    double y = one * one * ay + 2 * one * t * cy + t * t * by;
                    scene.line(previousX, previousY, x, y, color, 1.1);
                    previousX = x;
                    previousY = y;
                }
                links++;
            }
        }
        scene.text(cx, cy - 4, genomes.size() + " genomes", spec.style().foregroundColor(),
                fontSize + 1, true, SceneText.TextAnchor.CENTER, 0, "");
        scene.text(cx, cy + 16, links + " links", spec.style().mutedColor(),
                fontSize - 1, false, SceneText.TextAnchor.CENTER, 0, "");
    }

    private static String sequenceOf(String name, Set<String> known) {
        int separator = name.indexOf(31);
        if (separator > 0) {
            return name.substring(0, separator);
        }
        for (String sequence : known) {
            if (name.startsWith(sequence + " ")) {
                return sequence;
            }
        }
        return name;
    }

    private static String labelOf(String name, String sequence) {
        int separator = name.indexOf(31);
        if (separator >= 0 && separator + 1 < name.length()) {
            return name.substring(separator + 1);
        }
        String prefix = sequence + " ";
        return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    }

    private static List<ScenePoint> annularSector(
            double cx, double cy, double inner, double outer,
            double startAngle, double endAngle
    ) {
        int steps = Math.max(2, (int) Math.ceil(Math.abs(endAngle - startAngle) * 36));
        List<ScenePoint> points = new ArrayList<>();
        for (int step = 0; step <= steps; step++) {
            double angle = startAngle + (endAngle - startAngle) * step / steps;
            points.add(new ScenePoint(cx + Math.cos(angle) * outer, cy + Math.sin(angle) * outer));
        }
        for (int step = steps; step >= 0; step--) {
            double angle = startAngle + (endAngle - startAngle) * step / steps;
            points.add(new ScenePoint(cx + Math.cos(angle) * inner, cy + Math.sin(angle) * inner));
        }
        return points;
    }

    private static void drawScatter(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            String color = color(spec, seriesIndex);
            for (int index = 0; index < series.x().size(); index++) {
                double x = left + normalize(series.x().get(index), bounds.minX, bounds.maxX) * width;
                double y = top + height - normalize(series.y().get(index), bounds.minY, bounds.maxY) * height;
                String tooltip = series.name() + " x=" + format(series.x().get(index))
                        + " y=" + format(series.y().get(index));
                scene.circle(x, y, 4.5, color, "#FFFFFF", 0.7, 0.88, tooltip);
            }
        }
    }

    private static void drawLines(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < series.x().size(); i++) {
                order.add(i);
            }
            order.sort(Comparator.comparingDouble(i -> series.x().get(i)));
            double previousX = 0;
            double previousY = 0;
            for (int index = 0; index < order.size(); index++) {
                int pointIndex = order.get(index);
                double x = left + normalize(series.x().get(pointIndex), bounds.minX, bounds.maxX) * width;
                double y = top + height - normalize(series.y().get(pointIndex), bounds.minY, bounds.maxY) * height;
                if (index > 0) {
                    scene.line(previousX, previousY, x, y, color(spec, seriesIndex), spec.style().lineWidth());
                }
                previousX = x;
                previousY = y;
            }
        }
    }

    private static void drawBubbles(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        double maxSize = data.series().stream().flatMap(series -> series.sizes().stream())
                .mapToDouble(Double::doubleValue).max().orElse(1);
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            String color = color(spec, seriesIndex);
            for (int index = 0; index < series.x().size(); index++) {
                double x = left + normalize(series.x().get(index), bounds.minX, bounds.maxX) * width;
                double y = top + height - normalize(series.y().get(index), bounds.minY, bounds.maxY) * height;
                double radius = 3 + 13 * Math.sqrt(Math.max(0, series.sizes().get(index)) / Math.max(1, maxSize));
                String tooltip = series.name() + " x=" + format(series.x().get(index))
                        + " y=" + format(series.y().get(index))
                        + " size=" + format(series.sizes().get(index));
                scene.circle(x, y, radius, color, "#FFFFFF", 0.7, 0.55, tooltip);
            }
        }
    }

    private static void drawSegments(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            String color = color(spec, seriesIndex);
            for (int index = 0; index + 1 < series.x().size(); index += 2) {
                double x1 = left + normalize(series.x().get(index), bounds.minX, bounds.maxX) * width;
                double y1 = top + height - normalize(series.y().get(index), bounds.minY, bounds.maxY) * height;
                double x2 = left + normalize(series.x().get(index + 1), bounds.minX, bounds.maxX) * width;
                double y2 = top + height - normalize(series.y().get(index + 1), bounds.minY, bounds.maxY) * height;
                scene.line(x1, y1, x2, y2, color, spec.style().lineWidth());
            }
        }
    }

    private static void drawBars(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        int categories = Math.max(1, data.categories().size());
        int seriesCount = Math.max(1, data.series().size());
        double groupWidth = width / categories;
        double barWidth = groupWidth * 0.72 / seriesCount;
        double zeroY = top + height - normalize(0, bounds.minY, bounds.maxY) * height;
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            for (int index = 0; index < series.x().size(); index++) {
                double category = Math.max(0, Math.min(categories - 1, Math.round(series.x().get(index))));
                double value = series.y().get(index);
                double y = top + height - normalize(value, bounds.minY, bounds.maxY) * height;
                double x = left + category * groupWidth + (groupWidth - barWidth * seriesCount) / 2
                        + seriesIndex * barWidth;
                scene.rect(x, Math.min(y, zeroY), barWidth * 0.92, Math.max(1, Math.abs(zeroY - y)),
                        color(spec, seriesIndex), "#FFFFFF", 0.4, 0.86,
                        series.name() + " " + categoryLabel(data, (int) category) + "=" + format(value));
            }
        }
    }

    private static void drawStackedBars(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        int categories = Math.max(1, data.categories().size());
        double groupWidth = width / categories;
        double barWidth = groupWidth * 0.62;
        double[] totals = new double[categories];
        for (GenericPlotData.GenericSeries series : data.series()) {
            for (int index = 0; index < series.x().size(); index++) {
                int category = Math.max(0, Math.min(categories - 1, (int) Math.round(series.x().get(index))));
                totals[category] += Math.max(0, series.y().get(index));
            }
        }
        double max = Math.max(bounds.maxY, java.util.Arrays.stream(totals).max().orElse(1));
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            GenericPlotData.GenericSeries series = data.series().get(seriesIndex);
            double[] offsets = new double[categories];
            for (int index = 0; index < series.x().size(); index++) {
                int category = Math.max(0, Math.min(categories - 1, (int) Math.round(series.x().get(index))));
                double value = Math.max(0, series.y().get(index));
                double segmentHeight = value / max * height;
                double y = top + height - (offsets[category] + value) / max * height;
                double x = left + category * groupWidth + (groupWidth - barWidth) / 2;
                scene.rect(x, y, barWidth, Math.max(1, segmentHeight), color(spec, seriesIndex),
                        "#FFFFFF", 0.35, 0.92,
                        series.name() + " " + categoryLabel(data, category) + "=" + format(value));
                offsets[category] += value;
            }
        }
    }

    private static void drawBoxes(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        double slot = width / Math.max(1, data.series().size());
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            List<Double> values = data.series().get(seriesIndex).y().stream().sorted().toList();
            if (values.isEmpty()) {
                continue;
            }
            double q1 = quantile(values, 0.25);
            double median = quantile(values, 0.5);
            double q3 = quantile(values, 0.75);
            double min = values.getFirst();
            double max = values.getLast();
            double centerX = left + (seriesIndex + 0.5) * slot;
            double boxWidth = Math.min(110, slot * 0.55);
            double y1 = mapY(q1, top, height, bounds);
            double y3 = mapY(q3, top, height, bounds);
            scene.rect(centerX - boxWidth / 2, y3, boxWidth, Math.max(1, y1 - y3),
                    color(spec, seriesIndex), spec.style().foregroundColor(), 1.3, 0.75,
                    data.series().get(seriesIndex).name() + " n=" + values.size());
            double medianY = mapY(median, top, height, bounds);
            scene.line(centerX - boxWidth / 2, medianY, centerX + boxWidth / 2, medianY,
                    spec.style().foregroundColor(), 2.4);
            scene.line(centerX, mapY(min, top, height, bounds), centerX, y1,
                    spec.style().mutedColor(), 1.2);
            scene.line(centerX, y3, centerX, mapY(max, top, height, bounds),
                    spec.style().mutedColor(), 1.2);
            drawRawPoints(scene, spec, data, top, height, bounds,
                    seriesIndex, centerX, boxWidth * 0.30);
        }
    }

    private static void drawViolins(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        double slot = width / Math.max(1, data.series().size());
        for (int seriesIndex = 0; seriesIndex < data.series().size(); seriesIndex++) {
            List<Double> values = data.series().get(seriesIndex).y();
            if (values.isEmpty()) {
                continue;
            }
            double centerX = left + (seriesIndex + 0.5) * slot;
            double halfWidth = Math.min(56, slot * 0.30);
            double min = values.stream().mapToDouble(Double::doubleValue).min().orElse(bounds.minY);
            double max = values.stream().mapToDouble(Double::doubleValue).max().orElse(bounds.maxY);
            List<ScenePoint> points = new ArrayList<>();
            int steps = 40;
            for (int step = 0; step <= steps; step++) {
                double value = min + (max - min) * step / steps;
                double density = density(values, value, Math.max(1e-9, (max - min) / 12));
                points.add(new ScenePoint(centerX + halfWidth * density, mapY(value, top, height, bounds)));
            }
            for (int step = steps; step >= 0; step--) {
                double value = min + (max - min) * step / steps;
                double density = density(values, value, Math.max(1e-9, (max - min) / 12));
                points.add(new ScenePoint(centerX - halfWidth * density, mapY(value, top, height, bounds)));
            }
            scene.polygon(points, color(spec, seriesIndex), spec.style().foregroundColor(), 1.1,
                    data.series().get(seriesIndex).name() + " n=" + values.size());
            drawRawPoints(scene, spec, data, top, height, bounds,
                    seriesIndex, centerX, halfWidth * 0.55);
        }
    }

    private static void drawRawPoints(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double top, double height, Bounds bounds,
            int category, double centerX, double maxOffset
    ) {
        if (category < 0 || category >= data.rawPoints().size()) {
            return;
        }
        List<Double> points = data.rawPoints().get(category);
        int count = points.size();
        if (count == 0) {
            return;
        }
        double spacing = count <= 1 ? 0 : Math.min(14, 2 * maxOffset / Math.max(1, count - 1));
        String color = spec.style().foregroundColor();
        for (int pointIndex = 0; pointIndex < count; pointIndex++) {
            double value = points.get(pointIndex);
            if (!Double.isFinite(value)) {
                continue;
            }
            double offset = (pointIndex - (count - 1) / 2.0) * spacing;
            scene.circle(centerX + offset, mapY(value, top, height, bounds), 3.2,
                    color, "", 0, 1.0,
                    categoryLabel(data, category) + "=" + format(value));
        }
    }

    private static void drawSummaryBars(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, Bounds bounds
    ) {
        int categories = Math.max(1, data.categories().size());
        if (data.series().isEmpty()) {
            return;
        }
        GenericPlotData.GenericSeries means = data.series().getFirst();
        double slot = width / categories;
        double barRatio = data.barWidth() == null ? 2.0 / 3.0 : data.barWidth();
        double barWidth = slot * barRatio;
        double zeroY = mapY(0, top, height, bounds);
        String lineColor = spec.style().foregroundColor();
        for (int index = 0; index < means.x().size(); index++) {
            int category = (int) Math.max(0, Math.min(categories - 1, Math.round(means.x().get(index))));
            double mean = means.y().get(index);
            if (!Double.isFinite(mean)) {
                continue;
            }
            double error = index < means.errors().size() ? means.errors().get(index) : 0;
            if (!Double.isFinite(error)) {
                error = 0;
            }
            double barX = left + category * slot + (slot - barWidth) / 2;
            double barTop = mapY(mean, top, height, bounds);
            scene.rect(barX, Math.min(barTop, zeroY), barWidth, Math.max(1, Math.abs(zeroY - barTop)),
                    color(spec, category), lineColor, 1.3, 1.0,
                    categoryLabel(data, category) + " mean=" + format(mean));
            double centerX = barX + barWidth / 2;
            if (error > 0) {
                double upper = mapY(mean + error, top, height, bounds);
                double lower = mapY(mean - error, top, height, bounds);
                double cap = Math.min(22, barWidth * 0.22);
                scene.line(centerX, upper, centerX, lower, lineColor, 1.6);
                scene.line(centerX - cap, upper, centerX + cap, upper, lineColor, 1.6);
                scene.line(centerX - cap, lower, centerX + cap, lower, lineColor, 1.6);
            }
            if (category < data.rawPoints().size()) {
                List<Double> points = data.rawPoints().get(category);
                int count = points.size();
                double spacing = count <= 1 ? 0 : Math.min(14, barWidth * 0.60 / Math.max(1, count - 1));
                for (int pointIndex = 0; pointIndex < count; pointIndex++) {
                    double value = points.get(pointIndex);
                    if (!Double.isFinite(value)) {
                        continue;
                    }
                    double offset = (pointIndex - (count - 1) / 2.0) * spacing;
                    scene.circle(centerX + offset, mapY(value, top, height, bounds), 3.4,
                            lineColor, "", 0, 1.0,
                            categoryLabel(data, category) + "=" + format(value));
                }
            }
        }
        drawComparisonBrackets(scene, spec, data, left, top, height, bounds, categories, slot);
    }

    private static void drawComparisonBrackets(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double height, Bounds bounds,
            int categories, double slot
    ) {
        if (data.comparisons().isEmpty()) {
            return;
        }
        int[] levels = comparisonLevels(data.comparisons(), categories);
        double baseY = mapY(dataMaximum(data), top, height, bounds) - 14;
        String lineColor = spec.style().foregroundColor();
        double fontSize = spec.style().baseFontSize();
        for (int index = 0; index < data.comparisons().size(); index++) {
            GenericPlotData.Comparison comparison = data.comparisons().get(index);
            int low = clampCategory(Math.min(comparison.groupA(), comparison.groupB()), categories);
            int high = clampCategory(Math.max(comparison.groupA(), comparison.groupB()), categories);
            double fromX = left + (low + 0.5) * slot;
            double toX = left + (high + 0.5) * slot;
            double y = baseY - levels[index] * 24;
            scene.line(fromX, y, toX, y, lineColor, 1.4);
            scene.line(fromX, y, fromX, y + 9, lineColor, 1.4);
            scene.line(toX, y, toX, y + 9, lineColor, 1.4);
            String label = comparison.label().isBlank() ? "ns" : comparison.label();
            scene.text((fromX + toX) / 2, y - 6, label, lineColor, fontSize, true,
                    SceneText.TextAnchor.CENTER, 0,
                    categoryLabel(data, low) + " vs " + categoryLabel(data, high));
        }
    }

    private static int[] comparisonLevels(List<GenericPlotData.Comparison> comparisons, int categories) {
        int[] levels = new int[comparisons.size()];
        for (int index = 0; index < comparisons.size(); index++) {
            int low = clampCategory(Math.min(
                    comparisons.get(index).groupA(), comparisons.get(index).groupB()), categories);
            int high = clampCategory(Math.max(
                    comparisons.get(index).groupA(), comparisons.get(index).groupB()), categories);
            int level = 0;
            boolean placed = false;
            while (!placed) {
                boolean overlaps = false;
                for (int previous = 0; previous < index; previous++) {
                    if (levels[previous] != level) {
                        continue;
                    }
                    int previousLow = clampCategory(Math.min(
                            comparisons.get(previous).groupA(), comparisons.get(previous).groupB()), categories);
                    int previousHigh = clampCategory(Math.max(
                            comparisons.get(previous).groupA(), comparisons.get(previous).groupB()), categories);
                    if (!(high < previousLow || low > previousHigh)) {
                        overlaps = true;
                        break;
                    }
                }
                if (overlaps) {
                    level++;
                } else {
                    placed = true;
                }
            }
            levels[index] = level;
        }
        return levels;
    }

    /**
     * Chooses a round upper axis bound that leaves exactly enough pixel room
     * for the significance brackets, instead of padding the data range and
     * rounding again.
     */
    private static Bounds summaryAxis(GenericPlotData data, Bounds bounds, double plotHeight) {
        double step = niceStep((bounds.maxY - bounds.minY) / 5.0);
        double niceMin = Math.floor(bounds.minY / step + 1e-9) * step;
        double niceMax = Math.ceil(bounds.maxY / step - 1e-9) * step;
        if (niceMax < bounds.maxY) {
            niceMax += step;
        }
        int[] levels = comparisonLevels(data.comparisons(), Math.max(1, data.categories().size()));
        int highest = 0;
        for (int level : levels) {
            highest = Math.max(highest, level);
        }
        double neededPixels = levels.length == 0 ? 6 : 34 + 24.0 * highest;
        double span = bounds.maxY - bounds.minY;
        if (span > 0 && neededPixels < plotHeight) {
            double requiredMax = bounds.minY + span / (1 - neededPixels / plotHeight);
            double increment = step / 4;
            double minimum = Math.ceil(requiredMax / increment - 1e-9) * increment;
            niceMax = Math.max(niceMax, minimum);
        }
        return new Bounds(bounds.minX, bounds.maxX, niceMin, niceMax);
    }

    private static int clampCategory(int value, int categories) {
        return Math.max(0, Math.min(categories - 1, value));
    }

    private static double dataMaximum(GenericPlotData data) {
        double maximum = 0;
        for (GenericPlotData.GenericSeries series : data.series()) {
            for (int index = 0; index < series.y().size(); index++) {
                double value = series.y().get(index);
                if (!Double.isFinite(value)) {
                    continue;
                }
                double error = index < series.errors().size() ? series.errors().get(index) : 0;
                maximum = Math.max(maximum, value + (Double.isFinite(error) ? error : 0));
            }
        }
        for (List<Double> points : data.rawPoints()) {
            for (double value : points) {
                if (Double.isFinite(value)) {
                    maximum = Math.max(maximum, value);
                }
            }
        }
        return maximum;
    }

    private static void drawSummaryYAxis(
            PlotSceneBuilder scene, PlotSpec spec, Bounds bounds,
            double left, double top, double plotHeight, double fontSize
    ) {
        double step = niceStep((bounds.maxY - bounds.minY) / 5.0);
        double start = Math.ceil(bounds.minY / step) * step;
        String color = spec.style().foregroundColor();
        for (double value = start; value <= bounds.maxY + step * 0.001; value += step) {
            double y = mapY(value, top, plotHeight, bounds);
            scene.line(left - 5, y, left, y, color, 1.3);
            scene.text(left - 10, y + 4, tickLabel(value, step),
                    color, fontSize - 1, false, SceneText.TextAnchor.RIGHT, 0, "");
        }
    }

    private static double niceStep(double rawStep) {
        if (!(rawStep > 0) || !Double.isFinite(rawStep)) {
            return 1;
        }
        double magnitude = Math.pow(10, Math.floor(Math.log10(rawStep)));
        double normalized = rawStep / magnitude;
        double candidate;
        if (normalized <= 1) {
            candidate = 1;
        } else if (normalized <= 2) {
            candidate = 2;
        } else if (normalized <= 2.5) {
            candidate = 2.5;
        } else if (normalized <= 5) {
            candidate = 5;
        } else {
            candidate = 10;
        }
        return candidate * magnitude;
    }

    private static String tickLabel(double value, double step) {
        if (step >= 1 && Math.rint(step) == step) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        if (step >= 0.1) {
            return String.format(Locale.ROOT, "%.1f", value);
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static final double LABEL_ROTATION = 35;

    /**
     * Category-axis labels are shown in full when they fit in a slot and
     * rotated and wrapped when they do not. The bottom inset grows with the
     * rotated label block so long names are never clipped by the canvas.
     */
    private record CategoryLabels(
            List<List<String>> labels,
            boolean rotated,
            double font,
            boolean bold,
            double bottomInset,
            double axisTitleOffset
    ) {
        boolean empty() {
            return labels.isEmpty();
        }
    }

    private static CategoryLabels categoryLabels(
            PlotSpec spec, GenericPlotData data, double fontSize, double plotWidth
    ) {
        if (!List.of("BAR", "BAR_SUMMARY", "BOX", "VIOLIN", "STACKED_BAR").contains(data.chart())) {
            return new CategoryLabels(List.of(), false, fontSize - 2, false, 0, 0);
        }
        int count = Math.max(data.categories().size(), data.series().size());
        if (count == 0) {
            return new CategoryLabels(List.of(), false, fontSize - 2, false, 0, 0);
        }
        String chart = data.chart();
        boolean prism = "BAR_SUMMARY".equals(chart) || "BOX".equals(chart) || "VIOLIN".equals(chart);
        boolean bold = prism;
        double labelFont = fontSize - 2;
        double slot = plotWidth / count;
        List<String> rawLabels = new ArrayList<>();
        boolean rotated = false;
        for (int index = 0; index < count; index++) {
            String label = !data.categories().isEmpty() && index < data.categories().size()
                    ? data.categories().get(index)
                    : data.series().size() > index ? data.series().get(index).name() : Integer.toString(index + 1);
            if (label.length() > 120) {
                label = label.substring(0, 117) + "...";
            }
            rawLabels.add(label);
            if (TextMetrics.width(label, bold, labelFont) > slot * 0.92) {
                rotated = true;
            }
        }
        double lineHeight = labelFont * 1.2;
        double sin = Math.sin(Math.toRadians(LABEL_ROTATION));
        double cos = Math.cos(Math.toRadians(LABEL_ROTATION));
        double wrapWidth = Math.min(150, Math.max(90, slot));
        List<List<String>> labels = new ArrayList<>();
        double maxLineWidth = 0;
        int maxLines = 0;
        for (String label : rawLabels) {
            List<String> lines;
            if (rotated) {
                lines = new ArrayList<>(TextMetrics.wrap(label, wrapWidth, labelFont));
                if (lines.size() > 4) {
                    lines = new ArrayList<>(lines.subList(0, 4));
                    lines.set(3, lines.get(3) + "...");
                }
            } else {
                lines = List.of(label);
            }
            labels.add(List.copyOf(lines));
            maxLines = Math.max(maxLines, lines.size());
            for (String line : lines) {
                maxLineWidth = Math.max(maxLineWidth, TextMetrics.width(line, bold, labelFont));
            }
        }
        if (!rotated) {
            double axisTitleOffset = 20 + labelFont + (data.xLabel().isBlank() ? 6 : 40);
            double inset = axisTitleOffset + (data.xLabel().isBlank() ? 6 : labelFont + 8);
            return new CategoryLabels(labels, false, labelFont, bold, inset, axisTitleOffset);
        }
        double vertical = maxLineWidth * sin + (maxLines - 1) * lineHeight * cos + labelFont * 0.3;
        double axisTitleOffset = 22 + vertical + (data.xLabel().isBlank() ? 8 : 40);
        double inset = axisTitleOffset + (data.xLabel().isBlank() ? 8 : labelFont + 8);
        return new CategoryLabels(labels, true, labelFont, bold,
                Math.min(inset, 320), axisTitleOffset);
    }

    private static void drawCategoryLabels(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, CategoryLabels layout
    ) {
        if (layout.empty()) {
            return;
        }
        int count = layout.labels().size();
        double slot = width / count;
        boolean prism = "BAR_SUMMARY".equals(data.chart()) || "BOX".equals(data.chart())
                || "VIOLIN".equals(data.chart());
        String color = prism ? spec.style().foregroundColor() : spec.style().mutedColor();
        double lineHeight = layout.font() * 1.2;
        double sin = Math.sin(Math.toRadians(LABEL_ROTATION));
        double cos = Math.cos(Math.toRadians(LABEL_ROTATION));
        for (int index = 0; index < count; index++) {
            double centerX = left + (index + 0.5) * slot;
            List<String> lines = layout.labels().get(index);
            if (!layout.rotated()) {
                scene.text(centerX, top + height + 20, lines.getFirst(),
                        color, layout.font(), layout.bold(), SceneText.TextAnchor.CENTER, 0, "");
                continue;
            }
            for (int line = 0; line < lines.size(); line++) {
                double dx = line * lineHeight * sin;
                double dy = line * lineHeight * cos;
                scene.text(centerX + dx, top + height + 18 + dy, lines.get(line),
                        color, layout.font(), layout.bold(),
                        SceneText.TextAnchor.RIGHT, -LABEL_ROTATION, "");
            }
        }
    }

    private static void drawXAxisTicks(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, double fontSize, Bounds bounds
    ) {
        if (List.of("BAR", "BAR_SUMMARY", "STACKED_BAR", "BOX", "VIOLIN").contains(data.chart())) {
            return;
        }
        for (int tick = 0; tick <= 5; tick++) {
            double x = left + tick * width / 5.0;
            double value = bounds.minX + tick * (bounds.maxX - bounds.minX) / 5.0;
            scene.line(x, top, x, top + height, "#E8ECEF", 0.7);
            scene.text(x, top + height + 20, format(value),
                    spec.style().mutedColor(), fontSize - 2, false, SceneText.TextAnchor.CENTER, 0, "");
        }
    }

    private static void drawLegend(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double fontSize
    ) {
        int count = Math.min(6, data.series().size());
        if (count < 2) {
            return;
        }
        double rowHeight = fontSize + 6;
        double boxWidth = Math.min(170, width * 0.35);
        double x = left + width - boxWidth - 8;
        double y = top + 10;
        for (int index = 0; index < count; index++) {
            String name = data.series().get(index).name();
            if (name == null || name.isBlank()) {
                name = "Series " + (index + 1);
            }
            if (name.length() > 20) {
                name = name.substring(0, 17) + "...";
            }
            scene.rect(x, y + index * rowHeight, 11, 11,
                    color(spec, index), spec.style().mutedColor(), 0.6, 0.95, name);
            scene.text(x + 17, y + index * rowHeight + 9, name,
                    spec.style().foregroundColor(), fontSize - 2, false,
                    SceneText.TextAnchor.LEFT, 0, "");
        }
    }

    private static void drawAxisLabels(
            PlotSceneBuilder scene, PlotSpec spec, GenericPlotData data,
            double left, double top, double width, double height, double fontSize,
            CategoryLabels layout, boolean prism
    ) {
        double axisFont = prism ? fontSize + 1 : fontSize;
        double xTitleOffset = layout.empty() ? (prism ? 56 : 52) : layout.axisTitleOffset();
        scene.text(left + width / 2, top + height + xTitleOffset, data.xLabel(),
                spec.style().foregroundColor(), axisFont, true, SceneText.TextAnchor.CENTER, 0, "");
        scene.text(prism ? 20 : 18, top + height / 2, data.yLabel(),
                spec.style().foregroundColor(), axisFont, true, SceneText.TextAnchor.CENTER, -90, "");
    }

    private static void drawTitle(
            PlotSceneBuilder scene, PlotSpec spec, double fontSize, int width, boolean centered
    ) {
        if (centered) {
            if (!spec.title().isBlank()) {
                scene.text(width / 2.0, 32, spec.title(), spec.style().foregroundColor(),
                        fontSize + 7, true, SceneText.TextAnchor.CENTER, 0, "");
            }
            if (!spec.subtitle().isBlank()) {
                scene.text(width / 2.0, 54, spec.subtitle(), spec.style().mutedColor(),
                        fontSize - 1, false, SceneText.TextAnchor.CENTER, 0, "");
            }
            return;
        }
        if (!spec.title().isBlank()) {
            scene.text(28, 34, spec.title(), spec.style().foregroundColor(), fontSize + 7, true);
        }
        if (!spec.subtitle().isBlank()) {
            scene.text(28, 55, spec.subtitle(), spec.style().mutedColor(), fontSize - 1);
        }
    }

    private static Bounds bounds(GenericPlotData data) {
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (GenericPlotData.GenericSeries series : data.series()) {
            for (int index = 0; index < series.x().size(); index++) {
                double x = series.x().get(index);
                double y = series.y().get(index);
                if (Double.isFinite(x)) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                }
                if (Double.isFinite(y)) {
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (minY == Double.POSITIVE_INFINITY) {
            minY = 0;
            maxY = 1;
        }
        if (minX == Double.POSITIVE_INFINITY) {
            minX = 0;
            maxX = Math.max(1, data.categories().size() - 1);
        }
        if (data.xMax() != null) {
            maxX = Math.max(maxX, data.xMax());
        }
        if (data.yMax() != null) {
            maxY = Math.max(maxY, data.yMax());
        }
        if ("SEGMENTS".equals(data.chart())) {
            minX = 0;
            minY = 0;
            maxX = Math.max(maxX, 1);
            maxY = Math.max(maxY, 1);
        }
        if ("BAR".equals(data.chart()) || "STACKED_BAR".equals(data.chart())) {
            minY = Math.min(0, minY);
        }
        if ("BAR_SUMMARY".equals(data.chart())) {
            for (GenericPlotData.GenericSeries series : data.series()) {
                for (int index = 0; index < series.y().size(); index++) {
                    double value = series.y().get(index);
                    if (!Double.isFinite(value)) {
                        continue;
                    }
                    double error = index < series.errors().size() ? series.errors().get(index) : 0;
                    if (Double.isFinite(error) && error > 0) {
                        maxY = Math.max(maxY, value + error);
                        minY = Math.min(minY, value - error);
                    }
                }
            }
            for (List<Double> points : data.rawPoints()) {
                for (double value : points) {
                    if (Double.isFinite(value)) {
                        minY = Math.min(minY, value);
                        maxY = Math.max(maxY, value);
                    }
                }
            }
            minY = Math.min(0, minY);
        }
        return new Bounds(minX, maxX, minY, maxY);
    }

    private static double normalize(double value, double min, double max) {
        return max <= min ? 0 : (value - min) / (max - min);
    }

    private static double mapY(double value, double top, double height, Bounds bounds) {
        return top + height - normalize(value, bounds.minY, bounds.maxY) * height;
    }

    private static String color(PlotSpec spec, int index) {
        return spec.style().palette().get(index % spec.style().palette().size());
    }

    private static String categoryLabel(GenericPlotData data, int index) {
        return index >= 0 && index < data.categories().size() ? data.categories().get(index) : Integer.toString(index + 1);
    }

    private static double quantile(List<Double> values, double fraction) {
        double position = (values.size() - 1) * fraction;
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        double weight = position - lower;
        return values.get(lower) * (1 - weight) + values.get(upper) * weight;
    }

    private static double density(List<Double> values, double point, double bandwidth) {
        double sum = 0;
        for (double value : values) {
            double z = (point - value) / bandwidth;
            sum += Math.exp(-0.5 * z * z);
        }
        return Math.min(1, sum / Math.max(1, values.size()) * 2.5);
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.4g", value);
    }

    private record Bounds(double minX, double maxX, double minY, double maxY) {
    }
}