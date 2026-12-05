package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CostEstimateTest {

  @Test
  void shouldCreateCostEstimateWithValidCosts() {
    assertDoesNotThrow(() -> new CostEstimate(100.0, 50.0));
  }

  @Test
  void shouldAllowZeroCosts() {
    assertDoesNotThrow(() -> new CostEstimate(0.0, 0.0));
  }

  @Test
  void shouldRejectNegativeCpuCost() {
    assertThrows(IllegalArgumentException.class, () -> new CostEstimate(-1.0, 10.0));
  }

  @Test
  void shouldRejectNegativeMemoryCost() {
    assertThrows(IllegalArgumentException.class, () -> new CostEstimate(10.0, -1.0));
  }

  @Test
  void shouldRejectNonFiniteCosts() {
    assertThrows(IllegalArgumentException.class, () -> new CostEstimate(Double.NaN, 10.0));
    assertThrows(
        IllegalArgumentException.class, () -> new CostEstimate(10.0, Double.POSITIVE_INFINITY));
  }
}
