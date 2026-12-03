package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CardinalityEstimatorRangeTest {

  private final CardinalityEstimator estimator = new CardinalityEstimator();

  private final TableStatistics statistics =
      new TableStatistics(
          10_000,
          Map.of(
              "salary",
              new ColumnStatistics(100, 500, new BigDecimal("10000"), new BigDecimal("100000"))));

  @Test
  void shouldEstimateGreaterThanPredicate() {
    assertEquals(
        4_750.0,
        estimator.estimateGreaterThanFilter(statistics, "salary", new BigDecimal("55000")),
        0.001);
  }

  @Test
  void shouldEstimateLessThanPredicate() {
    assertEquals(
        4_750.0,
        estimator.estimateLessThanFilter(statistics, "salary", new BigDecimal("55000")),
        0.001);
  }

  @Test
  void shouldEstimateBetweenPredicate() {
    assertEquals(
        4222.222222222222,
        estimator.estimateBetweenFilter(
            statistics, "salary", new BigDecimal("30000"), new BigDecimal("70000")),
        0.001);
  }

  @Test
  void shouldReturnZeroWhenGreaterThanMaximum() {
    assertEquals(
        0.0,
        estimator.estimateGreaterThanFilter(statistics, "salary", new BigDecimal("100000")),
        0.001);
  }

  @Test
  void shouldReturnZeroWhenLessThanMinimum() {
    assertEquals(
        0.0,
        estimator.estimateLessThanFilter(statistics, "salary", new BigDecimal("10000")),
        0.001);
  }

  @Test
  void shouldEstimateAllRowsWhenRangeCoversColumn() {
    assertEquals(
        9_500.0,
        estimator.estimateBetweenFilter(
            statistics, "salary", new BigDecimal("0"), new BigDecimal("200000")),
        0.001);
  }

  @Test
  void shouldRejectInvalidBetweenBounds() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            estimator.estimateBetweenFilter(
                statistics, "salary", new BigDecimal("70000"), new BigDecimal("30000")));
  }

  @Test
  void shouldEstimateSingleValueBetweenEqualBounds() {
    assertEquals(
        95.0,
        estimator.estimateBetweenFilter(
            statistics, "salary", new BigDecimal("55000"), new BigDecimal("55000")),
        0.001);
  }

  @Test
  void shouldReturnZeroForEqualBoundsOutsideColumnRange() {
    assertEquals(
        0.0,
        estimator.estimateBetweenFilter(
            statistics, "salary", new BigDecimal("150000"), new BigDecimal("150000")),
        0.001);
  }
}
