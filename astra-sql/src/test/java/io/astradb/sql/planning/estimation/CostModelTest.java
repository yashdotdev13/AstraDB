package io.astradb.sql.planning.estimation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CostModelTest {

  @Test
  void shouldCalculateDefaultWeightedCost() {
    CostModel costModel = new CostModel();

    double cost = costModel.calculateCost(new CostEstimate(100.0, 50.0));

    assertEquals(150.0, cost);
  }

  @Test
  void shouldCalculateCostUsingCustomWeights() {
    CostModel costModel = new CostModel(2.0, 3.0);

    double cost = costModel.calculateCost(new CostEstimate(100.0, 50.0));

    assertEquals(350.0, cost);
  }

  @Test
  void shouldSupportZeroWeightForCpu() {
    CostModel costModel = new CostModel(0.0, 2.0);

    assertEquals(100.0, costModel.calculateCost(new CostEstimate(100.0, 50.0)));
  }

  @Test
  void shouldSupportZeroWeightForMemory() {
    CostModel costModel = new CostModel(2.0, 0.0);

    assertEquals(200.0, costModel.calculateCost(new CostEstimate(100.0, 50.0)));
  }

  @Test
  void shouldRejectNegativeWeights() {
    assertThrows(IllegalArgumentException.class, () -> new CostModel(-1.0, 1.0));
  }

  @Test
  void shouldRejectNonFiniteWeights() {
    assertThrows(IllegalArgumentException.class, () -> new CostModel(Double.NaN, 1.0));
    assertThrows(
        IllegalArgumentException.class, () -> new CostModel(1.0, Double.POSITIVE_INFINITY));
  }

  @Test
  void shouldRejectBothWeightsBeingZero() {
    assertThrows(IllegalArgumentException.class, () -> new CostModel(0.0, 0.0));
  }

  @Test
  void shouldRejectNullCostEstimate() {
    CostModel costModel = new CostModel();

    assertThrows(NullPointerException.class, () -> costModel.calculateCost(null));
  }
}
