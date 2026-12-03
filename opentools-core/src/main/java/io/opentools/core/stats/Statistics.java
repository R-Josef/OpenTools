package io.opentools.core.stats;

import java.util.Arrays;
import java.util.List;

/**
 * Dependency-free statistical helpers shared by analysis and visualization tools.
 *
 * <p>The implementations intentionally mirror the small-sample formulas used by
 * the differential-expression tool: Welch's unequal-variance t-test, the
 * normal-approximation Mann-Whitney U test with tie correction, one-way ANOVA,
 * and Benjamini-Hochberg adjustment. They are numerical routines, not a
 * replacement for a full statistical model.</p>
 */
public final class Statistics {
    private Statistics() {
    }

    /**
     * Two-sample test result.
     *
     * @param statistic test statistic
     * @param degreesOfFreedom degrees of freedom (approximate for Welch)
     * @param pValue two-sided p-value
     */
    public record TwoSampleTest(double statistic, double degreesOfFreedom, double pValue) {
    }

    /**
     * Rank-based two-sample test result.
     *
     * @param statistic Mann-Whitney U statistic
     * @param zScore normal approximation z-score
     * @param pValue two-sided p-value
     */
    public record RankTest(double statistic, double zScore, double pValue) {
    }

    /**
     * One-way ANOVA result.
     *
     * @param statistic F statistic
     * @param dfBetween between-group degrees of freedom
     * @param dfWithin within-group degrees of freedom
     * @param pValue upper-tail p-value
     */
    public record AnovaResult(double statistic, double dfBetween, double dfWithin, double pValue) {
    }

    /**
     * Computes the arithmetic mean.
     *
     * @param values non-empty values
     * @return mean value
     */
    public static double mean(double[] values) {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("mean requires at least one value");
        }
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    /**
     * Computes the sample variance with {@code n - 1} in the denominator.
     *
     * @param values non-empty values
     * @return sample variance, zero for a single value
     */
    public static double sampleVariance(double[] values) {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("sampleVariance requires at least one value");
        }
        if (values.length < 2) {
            return 0;
        }
        double mean = mean(values);
        double sum = 0;
        for (double value : values) {
            sum += (value - mean) * (value - mean);
        }
        return sum / (values.length - 1.0);
    }

    /**
     * Computes the sample standard deviation.
     *
     * @param values non-empty values
     * @return sample standard deviation
     */
    public static double sampleStandardDeviation(double[] values) {
        return Math.sqrt(sampleVariance(values));
    }

    /**
     * Computes the standard error of the mean.
     *
     * @param values non-empty values
     * @return standard error
     */
    public static double standardError(double[] values) {
        return sampleStandardDeviation(values) / Math.sqrt(values.length);
    }

    /**
     * Computes the half-width of the two-sided confidence interval of the mean.
     *
     * @param values at least two values
     * @param confidence confidence level in (0, 1), for example {@code 0.95}
     * @return half-width of the confidence interval
     */
    public static double confidenceIntervalHalfWidth(double[] values, double confidence) {
        if (values == null || values.length < 2) {
            return 0;
        }
        if (!(confidence > 0 && confidence < 1)) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
        double probability = 1 - (1 - confidence) / 2;
        return studentTQuantile(probability, values.length - 1) * standardError(values);
    }

    /**
     * Runs Welch's unequal-variance two-sample t-test.
     *
     * @param a first group, at least two values
     * @param b second group, at least two values
     * @return test result
     */
    public static TwoSampleTest welchTTest(double[] a, double[] b) {
        if (a == null || b == null || a.length < 2 || b.length < 2) {
            throw new IllegalArgumentException("Welch t-test requires at least two values per group");
        }
        double meanA = mean(a);
        double meanB = mean(b);
        double varianceA = sampleVariance(a);
        double varianceB = sampleVariance(b);
        double denominator = Math.sqrt(varianceA / a.length + varianceB / b.length);
        double statistic = denominator == 0 ? 0 : (meanA - meanB) / denominator;
        double dfNumerator = Math.pow(varianceA / a.length + varianceB / b.length, 2);
        double dfDenominator = Math.pow(varianceA / a.length, 2) / (a.length - 1)
                + Math.pow(varianceB / b.length, 2) / (b.length - 1);
        double df = dfDenominator == 0 ? a.length + b.length - 2 : dfNumerator / dfDenominator;
        double pValue = denominator == 0 ? 1 : studentTTwoSidedP(statistic, df);
        return new TwoSampleTest(statistic, df, pValue);
    }

    /**
     * Runs the two-sided Mann-Whitney U test with a normal approximation and
     * tie correction.
     *
     * @param a first group, at least one value
     * @param b second group, at least one value
     * @return test result
     */
    public static RankTest mannWhitneyUTest(double[] a, double[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            throw new IllegalArgumentException("Mann-Whitney test requires at least one value per group");
        }
        int total = a.length + b.length;
        double[] combined = new double[total];
        System.arraycopy(a, 0, combined, 0, a.length);
        System.arraycopy(b, 0, combined, a.length, b.length);
        int[] ranks = ranks(combined);
        double rankSumA = 0;
        for (int index = 0; index < a.length; index++) {
            rankSumA += ranks[index];
        }
        double statistic = rankSumA - a.length * (a.length + 1) / 2.0;
        double expected = a.length * b.length / 2.0;
        double tieCorrection = tieCorrection(combined);
        double variance = a.length * b.length / 12.0
                * ((total + 1) - tieCorrection / (total * (total - 1.0)));
        double zScore = variance <= 0 ? 0 : (statistic - expected) / Math.sqrt(variance);
        double pValue = variance <= 0 ? 1 : erfc(Math.abs(zScore) / Math.sqrt(2));
        return new RankTest(statistic, zScore, pValue);
    }

    /**
     * Runs a one-way analysis of variance.
     *
     * @param groups one value array per group, at least two groups
     * @return F statistic and p-value
     */
    public static AnovaResult oneWayAnova(List<double[]> groups) {
        if (groups == null || groups.size() < 2) {
            throw new IllegalArgumentException("ANOVA requires at least two groups");
        }
        int total = 0;
        for (double[] values : groups) {
            total += values.length;
        }
        if (total <= groups.size()) {
            throw new IllegalArgumentException("ANOVA requires at least two values overall");
        }
        double grandMean = 0;
        for (double[] values : groups) {
            grandMean += mean(values) * values.length;
        }
        grandMean /= total;
        double between = 0;
        double within = 0;
        for (double[] values : groups) {
            double mean = mean(values);
            between += values.length * (mean - grandMean) * (mean - grandMean);
            within += sampleVariance(values) * (values.length - 1);
        }
        int dfBetween = groups.size() - 1;
        int dfWithin = total - groups.size();
        double statistic = within == 0 ? 0 : (between / dfBetween) / (within / dfWithin);
        double pValue = within == 0 ? 1 : regularizedIncompleteBeta(
                dfWithin / 2.0, dfBetween / 2.0,
                dfWithin / (dfWithin + dfBetween * statistic));
        return new AnovaResult(statistic, dfBetween, dfWithin, pValue);
    }

    /**
     * Adjusts p-values with the Benjamini-Hochberg procedure.
     *
     * @param pValues raw p-values
     * @return adjusted p-values in the input order
     */
    public static double[] benjaminiHochberg(double[] pValues) {
        if (pValues == null || pValues.length == 0) {
            return new double[0];
        }
        int count = pValues.length;
        Integer[] order = new Integer[count];
        for (int index = 0; index < count; index++) {
            order[index] = index;
        }
        Arrays.sort(order, (left, right) -> Double.compare(pValues[left], pValues[right]));
        double[] adjusted = new double[count];
        double previous = 1;
        for (int index = count - 1; index >= 0; index--) {
            int original = order[index];
            previous = Math.min(previous, pValues[original] * count / (index + 1.0));
            adjusted[original] = Math.min(1, previous);
        }
        return adjusted;
    }

    /**
     * Returns the two-sided p-value of a Student t statistic.
     *
     * @param t t statistic
     * @param df degrees of freedom
     * @return two-sided p-value
     */
    public static double studentTTwoSidedP(double t, double df) {
        if (Double.isNaN(t) || df <= 0) {
            return 1;
        }
        return regularizedIncompleteBeta(df / 2.0, 0.5, df / (df + t * t));
    }

    /**
     * Returns the quantile of the Student t distribution for a cumulative
     * probability.
     *
     * @param probability cumulative probability in (0, 1), for example 0.975
     * @param df degrees of freedom
     * @return t quantile
     */
    public static double studentTQuantile(double probability, double df) {
        if (df <= 0) {
            throw new IllegalArgumentException("degrees of freedom must be positive");
        }
        if (!(probability > 0 && probability < 1)) {
            throw new IllegalArgumentException("probability must be between 0 and 1");
        }
        double target = 2 * (1 - probability);
        double low = 0;
        double high = 1;
        while (high < 1e12 && studentTTwoSidedP(high, df) > target) {
            high *= 2;
        }
        for (int iteration = 0; iteration < 300; iteration++) {
            double middle = (low + high) / 2;
            if (studentTTwoSidedP(middle, df) > target) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return (low + high) / 2;
    }

    private static int[] ranks(double[] values) {
        Integer[] order = new Integer[values.length];
        for (int index = 0; index < values.length; index++) {
            order[index] = index;
        }
        Arrays.sort(order, (left, right) -> Double.compare(values[left], values[right]));
        int[] ranks = new int[values.length];
        int index = 0;
        while (index < order.length) {
            int end = index + 1;
            while (end < order.length && Double.compare(values[order[end]], values[order[index]]) == 0) {
                end++;
            }
            double rank = (index + 1 + end) / 2.0;
            for (int cursor = index; cursor < end; cursor++) {
                ranks[order[cursor]] = (int) Math.round(rank);
            }
            index = end;
        }
        return ranks;
    }

    private static double tieCorrection(double[] values) {
        java.util.Map<Double, Integer> counts = new java.util.LinkedHashMap<>();
        for (double value : values) {
            counts.merge(value, 1, Integer::sum);
        }
        double correction = 0;
        for (int count : counts.values()) {
            correction += (double) count * count * count - count;
        }
        return correction;
    }

    private static double regularizedIncompleteBeta(double a, double b, double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        double bt = Math.exp(logGamma(a + b) - logGamma(a) - logGamma(b)
                + a * Math.log(x) + b * Math.log1p(-x));
        if (x < (a + 1) / (a + b + 2)) {
            return bt * betaContinuedFraction(a, b, x) / a;
        }
        return 1 - bt * betaContinuedFraction(b, a, 1 - x) / b;
    }

    private static double betaContinuedFraction(double a, double b, double x) {
        final int maxIterations = 200;
        final double epsilon = 3e-12;
        final double tiny = 1e-300;
        double qab = a + b;
        double qap = a + 1;
        double qam = a - 1;
        double c = 1;
        double d = 1 - qab * x / qap;
        if (Math.abs(d) < tiny) d = tiny;
        d = 1 / d;
        double h = d;
        for (int m = 1; m <= maxIterations; m++) {
            int m2 = 2 * m;
            double aa = m * (b - m) * x / ((qam + m2) * (a + m2));
            d = 1 + aa * d;
            if (Math.abs(d) < tiny) d = tiny;
            c = 1 + aa / c;
            if (Math.abs(c) < tiny) c = tiny;
            d = 1 / d;
            h *= d * c;
            aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2));
            d = 1 + aa * d;
            if (Math.abs(d) < tiny) d = tiny;
            c = 1 + aa / c;
            if (Math.abs(c) < tiny) c = tiny;
            d = 1 / d;
            double delta = d * c;
            h *= delta;
            if (Math.abs(delta - 1) < epsilon) {
                break;
            }
        }
        return h;
    }

    private static double logGamma(double x) {
        double[] coefficients = {
                76.18009172947146, -86.50532032941677, 24.01409824083091,
                -1.231739572450155, 0.1208650973866179e-2, -0.5395239384953e-5
        };
        double y = x;
        double tmp = x + 5.5;
        tmp -= (x + 0.5) * Math.log(tmp);
        double series = 1.000000000190015;
        for (double coefficient : coefficients) {
            y += 1;
            series += coefficient / y;
        }
        return -tmp + Math.log(2.5066282746310005 * series / x);
    }

    private static double erfc(double x) {
        double z = Math.abs(x);
        double t = 1 / (1 + 0.5 * z);
        double result = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368
                + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806
                + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587
                + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? result : 2 - result;
    }
}
