package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CardinalityEstimatorSameColumnTest {

  private final CardinalityEstimator estimator = new CardinalityEstimator();

  private final TableStatistics statistics =
      new TableStatistics(
          10_000,
          Map.of(
              "salary",
              new ColumnStatistics(100, 500, new BigDecimal("10000"), new BigDecimal("100000"))));

  @Test
  void shouldEstimateOverlappingAndRanges() {
    assertEquals(
        3_166.6666666666665,
        estimator.estimateAndRangeFilter(
            statistics, "salary", new BigDecimal("50000"), null, new BigDecimal("70000"), null),
        0.001);
  }

  @Test
  void shouldEstimateAndRangeWithLowerAndUpperBounds() {
    assertEquals(
        3_166.6666666666665,
        estimator.estimateAndRangeFilter(
            statistics, "salary", new BigDecimal("50000"), null, null, new BigDecimal("80000")),
        0.001);
  }

  @Test
  void shouldReturnZeroForDisjointAndRanges() {
    assertEquals(
        0.0,
        estimator.estimateAndRangeFilter(
            statistics, "salary", new BigDecimal("80000"), null, null, new BigDecimal("70000")),
        0.001);
  }

  @Test
  void shouldRejectNullTableStatistics() {
    assertThrows(
        NullPointerException.class,
        () ->
            estimator.estimateAndRangeFilter(
                null, "salary", new BigDecimal("50000"), null, new BigDecimal("70000"), null));
  }

  @Test
  void shouldRejectMissingColumnName() {
    assertThrows(
        NullPointerException.class,
        () ->
            estimator.estimateAndRangeFilter(
                statistics, null, new BigDecimal("50000"), null, new BigDecimal("70000"), null));
  }

  @Test
  void shouldEstimateOrForDisjointRanges() {
    assertEquals(
        4222.222222222222,
        estimator.estimateOrRangeFilter(
            statistics, "salary", null, new BigDecimal("30000"), new BigDecimal("80000"), null),
        0.001);
  }

  @Test
  void shouldEstimateOrForOverlappingRanges() {
    assertEquals(
        5277.777777777778,
        estimator.estimateOrRangeFilter(
            statistics,
            "salary",
            new BigDecimal("30000"),
            new BigDecimal("70000"),
            new BigDecimal("50000"),
            new BigDecimal("80000")),
        0.001);
  }

  @Test
  void shouldEstimateOrWhenOneRangeContainsAnother() {
    assertEquals(
        5277.777777777778,
        estimator.estimateOrRangeFilter(
            statistics,
            "salary",
            new BigDecimal("30000"),
            new BigDecimal("80000"),
            new BigDecimal("50000"),
            new BigDecimal("70000")),
        0.001);
  }

  @Test
  void shouldEstimateOrWhenOneRangeIsUnbounded() {
    assertEquals(
        9500.0,
        estimator.estimateOrRangeFilter(
            statistics, "salary", null, new BigDecimal("70000"), new BigDecimal("50000"), null),
        0.001);
  }

  @Test
  void shouldReturnAllNonNullRowsWhenOneRangeIsUnboundedOnBothSides() {
    assertEquals(
        9_500.0,
        estimator.estimateOrRangeFilter(
            statistics, "salary", null, null, new BigDecimal("50000"), null),
        0.001);
  }

  @Test
  void shouldReturnFallbackEstimateWhenColumnStatisticsAreMissing() {
    TableStatistics statisticsWithoutColumn = new TableStatistics(10_000, Map.of());

    assertEquals(
        1_000.0,
        estimator.estimateOrRangeFilter(
            statisticsWithoutColumn,
            "unknown_column",
            null,
            new BigDecimal("30000"),
            new BigDecimal("80000"),
            null),
        0.001);
  }

  @Test
  void shouldRejectNullTableStatisticsForOrRange() {
    assertThrows(
        NullPointerException.class,
        () ->
            estimator.estimateOrRangeFilter(
                null, "salary", null, new BigDecimal("30000"), new BigDecimal("80000"), null));
  }

  @Test
  void shouldRejectNullColumnNameForOrRange() {
    assertThrows(
        NullPointerException.class,
        () ->
            estimator.estimateOrRangeFilter(
                statistics, null, null, new BigDecimal("30000"), new BigDecimal("80000"), null));
  }
}
