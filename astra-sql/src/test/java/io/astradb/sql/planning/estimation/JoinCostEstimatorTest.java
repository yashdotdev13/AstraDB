package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JoinCostEstimatorTest {

  private final JoinCostEstimator estimator = new JoinCostEstimator();
  private final CardinalityEstimator cardinalityEstimator = new CardinalityEstimator();

  @Test
  void shouldEstimateHashJoinCost() {
    CostEstimate estimate = estimator.estimateHashJoin(1_000, 500, 2_000);

    assertEquals(3_500.0, estimate.cpuCost());
    assertEquals(500.0, estimate.memoryCost());
  }

  @Test
  void shouldEstimateNestedLoopJoinCost() {
    CostEstimate estimate = estimator.estimateNestedLoopJoin(1_000, 500, 2_000);

    assertEquals(502_000.0, estimate.cpuCost());
    assertEquals(3_500.0, estimate.memoryCost());
  }

  @Test
  void shouldReturnZeroCostForEmptyInputs() {
    CostEstimate hashEstimate = estimator.estimateHashJoin(0, 0, 0);
    CostEstimate nestedEstimate = estimator.estimateNestedLoopJoin(0, 0, 0);

    assertEquals(0.0, hashEstimate.cpuCost());
    assertEquals(0.0, hashEstimate.memoryCost());
    assertEquals(0.0, nestedEstimate.cpuCost());
    assertEquals(0.0, nestedEstimate.memoryCost());
  }

  @Test
  void shouldHandleOneEmptyInput() {
    CostEstimate estimate = estimator.estimateHashJoin(1_000, 0, 0);

    assertEquals(1_000.0, estimate.cpuCost());
    assertEquals(0.0, estimate.memoryCost());
  }

  @Test
  void shouldHandleLargeRowCountsWithoutLongMultiplicationOverflow() {
    CostEstimate estimate = estimator.estimateNestedLoopJoin(100_000, 100_000, 0);

    assertEquals(10_000_000_000.0, estimate.cpuCost());
  }

  @Test
  void shouldRejectNegativeLeftRowCount() {
    assertThrows(IllegalArgumentException.class, () -> estimator.estimateHashJoin(-1, 10, 5));
  }

  @Test
  void shouldRejectNegativeRightRowCount() {
    assertThrows(IllegalArgumentException.class, () -> estimator.estimateNestedLoopJoin(10, -1, 5));
  }

  @Test
  void shouldRejectNegativeOutputRowCount() {
    assertThrows(IllegalArgumentException.class, () -> estimator.estimateHashJoin(10, 10, -1));
  }

  @Test
  void shouldEstimateInnerHashJoinUsingTableStatistics() {
    TableStatistics left = createStatistics(100, 10);
    TableStatistics right = createStatistics(200, 20);

    CostEstimate estimate =
        estimator.estimateInnerHashJoin(left, "id", right, "id", cardinalityEstimator);

    assertEquals(1_300.0, estimate.cpuCost());
    assertEquals(200.0, estimate.memoryCost());
  }

  @Test
  void shouldEstimateInnerNestedLoopJoinUsingTableStatistics() {
    TableStatistics left = createStatistics(100, 10);
    TableStatistics right = createStatistics(200, 20);

    CostEstimate estimate =
        estimator.estimateInnerNestedLoopJoin(left, "id", right, "id", cardinalityEstimator);

    assertEquals(21_000.0, estimate.cpuCost());
    assertEquals(1_300.0, estimate.memoryCost());
  }

  @Test
  void shouldEstimateLeftNestedLoopJoinUsingTableStatistics() {
    TableStatistics left = createStatistics(100, 10);
    TableStatistics right = createStatistics(200, 20);

    CostEstimate estimate =
        estimator.estimateLeftNestedLoopJoin(left, "id", right, "id", cardinalityEstimator);

    assertEquals(21_000.0, estimate.cpuCost());
    assertEquals(1_300.0, estimate.memoryCost());
  }

  private TableStatistics createStatistics(long rowCount, long distinctCount) {
    return new TableStatistics(rowCount, Map.of("id", new ColumnStatistics(distinctCount, 0)));
  }
}
