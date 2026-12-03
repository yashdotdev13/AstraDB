package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CardinalityEstimatorJoinTest {

  private CardinalityEstimator estimator;

  @BeforeEach
  void setUp() {
    estimator = new CardinalityEstimator();
  }

  @Test
  void shouldEstimateInnerJoinWithEqualDistinctCounts() {
    TableStatistics employees =
        new TableStatistics(10_000, Map.of("DEPARTMENT_ID", new ColumnStatistics(100, 200)));

    TableStatistics departments =
        new TableStatistics(100, Map.of("ID", new ColumnStatistics(100, 0)));

    double result = estimator.estimateInnerJoin(employees, "DEPARTMENT_ID", departments, "ID");

    assertEquals(9_800.0, result, 0.001);
  }

  @Test
  void shouldEstimateInnerJoinWithDifferentDistinctCounts() {
    TableStatistics orders =
        new TableStatistics(1_000, Map.of("CUSTOMER_ID", new ColumnStatistics(100, 0)));

    TableStatistics customers = new TableStatistics(500, Map.of("ID", new ColumnStatistics(50, 0)));

    double result = estimator.estimateInnerJoin(orders, "CUSTOMER_ID", customers, "ID");

    assertEquals(5_000.0, result, 0.001);
  }

  @Test
  void shouldExcludeNullJoinKeysFromEstimation() {
    TableStatistics orders =
        new TableStatistics(1_000, Map.of("CUSTOMER_ID", new ColumnStatistics(80, 200)));

    TableStatistics customers =
        new TableStatistics(100, Map.of("ID", new ColumnStatistics(30, 10)));

    double result = estimator.estimateInnerJoin(orders, "CUSTOMER_ID", customers, "ID");

    assertEquals(900.0, result, 0.001);
  }

  @Test
  void shouldReturnZeroWhenLeftColumnHasNoDistinctValues() {
    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(0, 100)));

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = estimator.estimateInnerJoin(left, "ID", right, "ID");

    assertEquals(0.0, result);
  }

  @Test
  void shouldReturnZeroWhenRightColumnHasNoDistinctValues() {
    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(0, 100)));

    double result = estimator.estimateInnerJoin(left, "ID", right, "ID");

    assertEquals(0.0, result);
  }

  @Test
  void shouldUseDefaultJoinSelectivityWhenLeftColumnStatisticsAreMissing() {
    CardinalityEstimator customEstimator = new CardinalityEstimator(0.1, 0.1, 0.2);

    TableStatistics left = new TableStatistics(100, Map.of());

    TableStatistics right = new TableStatistics(50, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = customEstimator.estimateInnerJoin(left, "UNKNOWN", right, "ID");

    assertEquals(1_000.0, result, 0.001);
  }

  @Test
  void shouldUseDefaultJoinSelectivityWhenRightColumnStatisticsAreMissing() {
    CardinalityEstimator customEstimator = new CardinalityEstimator(0.1, 0.1, 0.2);

    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    TableStatistics right = new TableStatistics(50, Map.of());

    double result = customEstimator.estimateInnerJoin(left, "ID", right, "UNKNOWN");

    assertEquals(1_000.0, result, 0.001);
  }

  @Test
  void shouldReturnZeroWhenEitherTableIsEmpty() {
    TableStatistics left = new TableStatistics(0, Map.of());

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = estimator.estimateInnerJoin(left, "ID", right, "ID");

    assertEquals(0.0, result);
  }

  @Test
  void shouldRejectNullLeftStatistics() {
    TableStatistics right = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateInnerJoin(null, "ID", right, "ID"));
  }

  @Test
  void shouldRejectNullRightStatistics() {
    TableStatistics left = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateInnerJoin(left, "ID", null, "ID"));
  }

  @Test
  void shouldRejectNullLeftColumn() {
    TableStatistics left = new TableStatistics(100, Map.of());
    TableStatistics right = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateInnerJoin(left, null, right, "ID"));
  }

  @Test
  void shouldRejectNullRightColumn() {
    TableStatistics left = new TableStatistics(100, Map.of());
    TableStatistics right = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateInnerJoin(left, "ID", right, null));
  }

  @Test
  void shouldRejectInvalidDefaultJoinSelectivity() {
    assertThrows(IllegalArgumentException.class, () -> new CardinalityEstimator(0.1, 0.1, 1.5));
  }

  @Test
  void shouldEstimateLeftJoinWithDifferentDistinctCounts() {
    TableStatistics employees =
        new TableStatistics(1_000, Map.of("DEPARTMENT_ID", new ColumnStatistics(100, 100)));

    TableStatistics departments =
        new TableStatistics(50, Map.of("ID", new ColumnStatistics(50, 0)));

    double result = estimator.estimateLeftJoin(employees, "DEPARTMENT_ID", departments, "ID");

    assertEquals(1_000.0, result, 0.001);
  }

  @Test
  void shouldEstimateLeftJoinWhenAllLeftKeysMatch() {
    TableStatistics orders =
        new TableStatistics(1_000, Map.of("CUSTOMER_ID", new ColumnStatistics(50, 0)));

    TableStatistics customers =
        new TableStatistics(100, Map.of("ID", new ColumnStatistics(100, 0)));

    double result = estimator.estimateLeftJoin(orders, "CUSTOMER_ID", customers, "ID");

    assertEquals(1_000.0, result, 0.001);
  }

  @Test
  void shouldPreserveAllLeftRowsWhenRightColumnHasNoDistinctValues() {
    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(0, 100)));

    double result = estimator.estimateLeftJoin(left, "ID", right, "ID");

    assertEquals(100.0, result, 0.001);
  }

  @Test
  void shouldPreserveAllLeftRowsWhenLeftColumnHasNoDistinctValues() {
    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(0, 100)));

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = estimator.estimateLeftJoin(left, "ID", right, "ID");

    assertEquals(100.0, result, 0.001);
  }

  @Test
  void shouldUseFallbackWhenLeftJoinColumnStatisticsAreMissing() {
    TableStatistics left = new TableStatistics(100, Map.of());

    TableStatistics right = new TableStatistics(50, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = estimator.estimateLeftJoin(left, "UNKNOWN", right, "ID");

    assertEquals(500.0, result, 0.001);
  }

  @Test
  void shouldUseFallbackWhenRightJoinColumnStatisticsAreMissing() {
    TableStatistics left = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    TableStatistics right = new TableStatistics(50, Map.of());

    double result = estimator.estimateLeftJoin(left, "ID", right, "UNKNOWN");

    assertEquals(500.0, result, 0.001);
  }

  @Test
  void shouldReturnZeroWhenLeftTableIsEmpty() {
    TableStatistics left = new TableStatistics(0, Map.of());

    TableStatistics right = new TableStatistics(100, Map.of("ID", new ColumnStatistics(10, 0)));

    double result = estimator.estimateLeftJoin(left, "ID", right, "ID");

    assertEquals(0.0, result);
  }

  @Test
  void shouldRejectNullLeftStatisticsForLeftJoin() {
    TableStatistics right = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateLeftJoin(null, "ID", right, "ID"));
  }

  @Test
  void shouldRejectNullRightStatisticsForLeftJoin() {
    TableStatistics left = new TableStatistics(100, Map.of());

    assertThrows(
        NullPointerException.class, () -> estimator.estimateLeftJoin(left, "ID", null, "ID"));
  }
}
