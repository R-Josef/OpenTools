package io.opentools.visualization.model;

import java.util.List;

/**
 * Generic chart data.
 *
 * <p>{@code xMax} and {@code yMax} optionally pin the upper axis bounds; they
 * are used by segment plots such as BLAST dot plots, where the axis should span
 * the complete query or subject rather than only the observed hit coordinates.
 * Both values are {@code null} for ordinary charts.</p>
 *
 * <p>{@code rawPoints} holds the original observations per category for summary
 * charts that overlay individual values on aggregated marks. It is empty for
 * charts that do not draw raw observations. {@code comparisons} carries the
 * pairwise comparisons that summary charts annotate with significance brackets;
 * each entry references two category indexes. Both fields are empty for
 * ordinary charts and are optional in serialized plot documents. {@code barWidth}
 * optionally sets the bar width as a fraction of the category slot for summary
 * charts; it is {@code null} for other charts.</p>
 */
public record GenericPlotData(
        String chart,
        String xLabel,
        String yLabel,
        List<String> categories,
        List<GenericSeries> series,
        Double xMax,
        Double yMax,
        List<List<Double>> rawPoints,
        List<Comparison> comparisons,
        Double barWidth
) implements PlotData {
    public GenericPlotData {
        chart = chart == null || chart.isBlank() ? "SCATTER" : chart.toUpperCase(java.util.Locale.ROOT);
        xLabel = xLabel == null ? "" : xLabel;
        yLabel = yLabel == null ? "" : yLabel;
        categories = categories == null ? List.of() : List.copyOf(categories);
        series = series == null ? List.of() : List.copyOf(series);
        xMax = xMax != null && xMax > 0 && Double.isFinite(xMax) ? xMax : null;
        yMax = yMax != null && yMax > 0 && Double.isFinite(yMax) ? yMax : null;
        rawPoints = rawPoints == null
                ? List.of()
                : rawPoints.stream()
                        .map(points -> points == null ? List.<Double>of() : List.copyOf(points))
                        .toList();
        comparisons = comparisons == null ? List.of() : List.copyOf(comparisons);
        barWidth = barWidth != null && Double.isFinite(barWidth) && barWidth > 0 && barWidth <= 1
                ? barWidth : null;
    }

    /**
     * Creates data without explicit axis bounds or summary annotations.
     *
     * @param chart chart type
     * @param xLabel x-axis label
     * @param yLabel y-axis label
     * @param categories category labels
     * @param series data series
     */
    public GenericPlotData(
            String chart,
            String xLabel,
            String yLabel,
            List<String> categories,
            List<GenericSeries> series
    ) {
        this(chart, xLabel, yLabel, categories, series, null, null, List.of(), List.of(), null);
    }

    /**
     * Creates data with explicit axis bounds.
     *
     * @param chart chart type
     * @param xLabel x-axis label
     * @param yLabel y-axis label
     * @param categories category labels
     * @param series data series
     * @param xMax upper x-axis bound
     * @param yMax upper y-axis bound
     */
    public GenericPlotData(
            String chart,
            String xLabel,
            String yLabel,
            List<String> categories,
            List<GenericSeries> series,
            Double xMax,
            Double yMax
    ) {
        this(chart, xLabel, yLabel, categories, series, xMax, yMax, List.of(), List.of(), null);
    }

    /**
     * One annotated pairwise comparison between two categories.
     *
     * @param groupA first category index
     * @param groupB second category index
     * @param label rendered label, for example stars or a p-value
     */
    public record Comparison(int groupA, int groupB, String label) {
        public Comparison {
            if (groupA < 0 || groupB < 0) {
                throw new IllegalArgumentException("Comparison category indexes must be non-negative");
            }
            label = label == null ? "" : label;
        }
    }

    /**
     * One chart series.
     *
     * <p>{@code errors} optionally holds a symmetric half-width for each point,
     * used by summary charts to draw error bars. It is empty when the chart has
     * no error bars.</p>
     */
    public record GenericSeries(
            String name,
            List<Double> x,
            List<Double> y,
            List<Double> sizes,
            List<Double> errors
    ) {
        public GenericSeries {
            name = name == null || name.isBlank() ? "series" : name;
            x = x == null ? List.of() : List.copyOf(x);
            y = y == null ? List.of() : List.copyOf(y);
            sizes = sizes == null || sizes.isEmpty()
                    ? java.util.Collections.nCopies(x.size(), 1.0)
                    : List.copyOf(sizes);
            if (x.size() != y.size()) {
                throw new IllegalArgumentException("Generic plot x/y series lengths differ");
            }
            if (sizes.size() != x.size()) {
                throw new IllegalArgumentException("Generic plot size series length differs");
            }
            errors = errors == null || errors.isEmpty() ? List.of() : List.copyOf(errors);
            if (!errors.isEmpty() && errors.size() != x.size()) {
                throw new IllegalArgumentException("Generic plot error series length differs");
            }
        }

        /**
         * Creates a series without per-point sizes or errors.
         *
         * @param name series name
         * @param x x values
         * @param y y values
         */
        public GenericSeries(String name, List<Double> x, List<Double> y) {
            this(name, x, y, List.of(), List.of());
        }

        /**
         * Creates a series with per-point sizes but no errors.
         *
         * @param name series name
         * @param x x values
         * @param y y values
         * @param sizes per-point sizes
         */
        public GenericSeries(String name, List<Double> x, List<Double> y, List<Double> sizes) {
            this(name, x, y, sizes, List.of());
        }

        /**
         * Builder for series assembled incrementally.
         */
        public static final class Builder {
            private final String name;
            private final List<Double> x = new java.util.ArrayList<>();
            private final List<Double> y = new java.util.ArrayList<>();
            private final List<Double> sizes = new java.util.ArrayList<>();

            public Builder(String name) {
                this.name = name;
            }

            public Builder add(double xValue, double yValue) {
                return add(xValue, yValue, 1.0);
            }

            public Builder add(double xValue, double yValue, double size) {
                x.add(xValue);
                y.add(yValue);
                sizes.add(size);
                return this;
            }

            public GenericSeries build() {
                return new GenericSeries(name, x, y, sizes);
            }
        }
    }
}
