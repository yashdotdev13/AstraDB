package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.TableStatistics;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CardinalityEstimatorCompoundPredicateTest {

  private final CardinalityEstimator estimator = new CardinalityEstimator();

  private final TableStatistics statistics = new TableStatistics(10_000, Map.of());

  @Test
  void shouldEstimateAndPredicate() {
    assertEquals(800.0, estimator.estimateAndFilter(statistics, 4_000.0, 2_000.0), 0.001);
  }

  @Test
  void shouldEstimateOrPredicate() {
    assertEquals(5_200.0, estimator.estimateOrFilter(statistics, 4_000.0, 2_000.0), 0.001);
  }

  @Test
  void shouldReturnZeroForAndWhenOnePredicateMatchesNoRows() {
    assertEquals(0.0, estimator.estimateAndFilter(statistics, 0.0, 2_000.0), 0.001);
  }

  @Test
  void shouldReturnAllRowsForOrWhenOnePredicateMatchesAllRows() {
    assertEquals(10_000.0, estimator.estimateOrFilter(statistics, 10_000.0, 2_000.0), 0.001);
  }

  @Test
  void shouldRejectNegativeEstimates() {
    assertThrows(
        IllegalArgumentException.class,
        () -> estimator.estimateAndFilter(statistics, -1.0, 2_000.0));
  }

  @Test
  void shouldRejectEstimatesGreaterThanTableRowCount() {
    assertThrows(
        IllegalArgumentException.class,
        () -> estimator.estimateOrFilter(statistics, 10_001.0, 2_000.0));
  }
}
