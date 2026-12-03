package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CardinalityEstimatorTest {

  private final CardinalityEstimator estimator = new CardinalityEstimator();

  @Test
  void shouldEstimateEqualityFilterUsingDistinctCount() {
    TableStatistics statistics =
        new TableStatistics(10_000, Map.of("department", new ColumnStatistics(10, 500)));

    assertEquals(950.0, estimator.estimateEqualityFilter(statistics, "department"));
  }

  @Test
  void shouldEstimateEqualityFilterWithoutNullRows() {
    TableStatistics statistics =
        new TableStatistics(1_000, Map.of("status", new ColumnStatistics(4, 0)));

    assertEquals(250.0, estimator.estimateEqualityFilter(statistics, "status"));
  }

  @Test
  void shouldReturnZeroWhenColumnHasNoDistinctValues() {
    TableStatistics statistics =
        new TableStatistics(100, Map.of("department", new ColumnStatistics(0, 100)));

    assertEquals(0.0, estimator.estimateEqualityFilter(statistics, "department"));
  }

  @Test
  void shouldUseDefaultSelectivityWhenColumnStatisticsAreMissing() {
    TableStatistics statistics = new TableStatistics(1_000, Map.of());

    assertEquals(100.0, estimator.estimateEqualityFilter(statistics, "department"));
  }

  @Test
  void shouldEstimateIsNullUsingNullCount() {
    TableStatistics statistics =
        new TableStatistics(1_000, Map.of("department", new ColumnStatistics(10, 75)));

    assertEquals(75.0, estimator.estimateIsNullFilter(statistics, "department"));
  }

  @Test
  void shouldUseDefaultNullSelectivityWhenStatisticsAreMissing() {
    TableStatistics statistics = new TableStatistics(1_000, Map.of());

    assertEquals(100.0, estimator.estimateIsNullFilter(statistics, "department"));
  }

  @Test
  void shouldSupportCustomDefaultSelectivity() {
    CardinalityEstimator customEstimator = new CardinalityEstimator(0.2, 0.05);
    TableStatistics statistics = new TableStatistics(1_000, Map.of());

    assertEquals(200.0, customEstimator.estimateEqualityFilter(statistics, "name"));
    assertEquals(50.0, customEstimator.estimateIsNullFilter(statistics, "name"));
  }

  @Test
  void shouldRejectSelectivityGreaterThanOne() {
    assertThrows(IllegalArgumentException.class, () -> new CardinalityEstimator(1.1, 0.1));
  }

  @Test
  void shouldRejectNegativeSelectivity() {
    assertThrows(IllegalArgumentException.class, () -> new CardinalityEstimator(-0.1, 0.1));
  }

  @Test
  void shouldRejectNaNSelectivity() {
    assertThrows(IllegalArgumentException.class, () -> new CardinalityEstimator(Double.NaN, 0.1));
  }

  @Test
  void shouldRejectNullTableStatistics() {
    assertThrows(
        NullPointerException.class, () -> estimator.estimateEqualityFilter(null, "department"));
  }

  @Test
  void shouldRejectNullColumnName() {
    TableStatistics statistics = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateEqualityFilter(statistics, null));
  }
}
