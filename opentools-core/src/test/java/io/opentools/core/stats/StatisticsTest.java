package io.opentools.core.stats;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StatisticsTest {
    @Test
    void describesAndTestsTwoSamples() {
        double[] a = {10, 12};
        double[] b = {30, 32};

        assertEquals(11, Statistics.mean(a), 1e-12);
        assertEquals(2, Statistics.sampleVariance(a), 1e-12);
        assertEquals(Math.sqrt(2), Statistics.sampleStandardDeviation(a), 1e-12);
        assertEquals(1, Statistics.standardError(a), 1e-12);

        Statistics.TwoSampleTest test = Statistics.welchTTest(a, b);
        assertEquals(-14.142135623730951, test.statistic(), 1e-9);
        assertEquals(2, test.degreesOfFreedom(), 1e-9);
        assertTrue(test.pValue() > 0.004 && test.pValue() < 0.005, "p=" + test.pValue());
    }

    @Test
    void knowsStudentTQuantiles() {
        assertEquals(2.228138851986274, Statistics.studentTQuantile(0.975, 10), 1e-9);
        assertEquals(1.959963984540054, Statistics.studentTQuantile(0.975, 1_000_000), 1e-3);
        assertEquals(4.302652729911275, Statistics.studentTQuantile(0.975, 2), 1e-9);
    }

    @Test
    void computesConfidenceIntervalHalfWidth() {
        double[] values = {10, 12, 14, 16};
        double halfWidth = Statistics.confidenceIntervalHalfWidth(values, 0.95);
        double expected = Statistics.studentTQuantile(0.975, 3)
                * Statistics.standardError(values);
        assertEquals(expected, halfWidth, 1e-12);
        assertEquals(0, Statistics.confidenceIntervalHalfWidth(new double[]{3}, 0.95), 0);
    }

    @Test
    void computesOneWayAnova() {
        Statistics.AnovaResult result = Statistics.oneWayAnova(List.of(
                new double[]{1, 2, 3},
                new double[]{4, 5, 6},
                new double[]{7, 8, 9}
        ));
        assertEquals(27, result.statistic(), 1e-9);
        assertEquals(2, result.dfBetween(), 0);
        assertEquals(6, result.dfWithin(), 0);
        assertEquals(0.001, result.pValue(), 1e-9);
    }

    @Test
    void adjustsPValuesWithBenjaminiHochberg() {
        double[] adjusted = Statistics.benjaminiHochberg(new double[]{0.01, 0.04, 0.03});
        assertArrayEquals(new double[]{0.03, 0.04, 0.04}, adjusted, 1e-12);
    }

    @Test
    void rejectsEmptyAndSingletonInputsWhereUndefined() {
        assertThrows(IllegalArgumentException.class, () -> Statistics.mean(new double[0]));
        assertThrows(IllegalArgumentException.class,
                () -> Statistics.welchTTest(new double[]{1}, new double[]{2, 3}));
        assertThrows(IllegalArgumentException.class,
                () -> Statistics.oneWayAnova(List.of(new double[]{1})));
        assertEquals(0, Statistics.sampleVariance(new double[]{5}), 0);
    }
}
