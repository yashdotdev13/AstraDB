package io.astradb.queryexecutor.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.sql.planning.estimation.CostEstimate;
import io.astradb.sql.planning.estimation.CostModel;
import org.junit.jupiter.api.Test;

class JoinStrategySelectorTest {

  private final JoinStrategySelector selector = new JoinStrategySelector();

  @Test
  void shouldSelectHashJoinWhenItsCostIsLower() {
    CostEstimate hashCost = new CostEstimate(100.0, 50.0);
    CostEstimate nestedCost = new CostEstimate(500.0, 200.0);

    assertEquals(JoinStrategy.HASH_JOIN, selector.select(hashCost, nestedCost));
  }

  @Test
  void shouldSelectNestedLoopJoinWhenItsCostIsLower() {
    CostEstimate hashCost = new CostEstimate(500.0, 200.0);
    CostEstimate nestedCost = new CostEstimate(100.0, 50.0);

    assertEquals(JoinStrategy.NESTED_LOOP_JOIN, selector.select(hashCost, nestedCost));
  }

  @Test
  void shouldPreferHashJoinWhenCostsAreEqual() {
    CostEstimate hashCost = new CostEstimate(100.0, 50.0);
    CostEstimate nestedCost = new CostEstimate(100.0, 50.0);

    assertEquals(JoinStrategy.HASH_JOIN, selector.select(hashCost, nestedCost));
  }

  @Test
  void shouldUseCustomCostWeights() {
    JoinStrategySelector memoryFocusedSelector = new JoinStrategySelector(new CostModel(0.1, 10.0));

    CostEstimate hashCost = new CostEstimate(100.0, 20.0);
    CostEstimate nestedCost = new CostEstimate(500.0, 5.0);

    assertEquals(JoinStrategy.NESTED_LOOP_JOIN, memoryFocusedSelector.select(hashCost, nestedCost));
  }

  @Test
  void shouldRejectNullHashJoinEstimate() {
    assertThrows(
        NullPointerException.class, () -> selector.select(null, new CostEstimate(100.0, 50.0)));
  }

  @Test
  void shouldRejectNullNestedLoopEstimate() {
    assertThrows(
        NullPointerException.class, () -> selector.select(new CostEstimate(100.0, 50.0), null));
  }

  @Test
  void shouldRejectNullCostModel() {
    assertThrows(NullPointerException.class, () -> new JoinStrategySelector(null));
  }
}
