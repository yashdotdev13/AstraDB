package io.astradb.sql.planning.estimation;

import java.util.Objects;

/**
 * Calculates weighted costs for physical query execution strategies.
 *
 * <p>Costs are relative estimates, not actual execution time or memory usage.
 */
public final class CostModel {

  private final double cpuWeight;
  private final double memoryWeight;

  public CostModel() {
    this(1.0, 1.0);
  }

  public CostModel(double cpuWeight, double memoryWeight) {
    validateWeight(cpuWeight, "CPU weight");
    validateWeight(memoryWeight, "Memory weight");

    if (cpuWeight == 0.0 && memoryWeight == 0.0) {
      throw new IllegalArgumentException("At least one cost weight must be greater than zero");
    }

    this.cpuWeight = cpuWeight;
    this.memoryWeight = memoryWeight;
  }

  /**
   * Calculates the weighted total cost.
   *
   * @param estimate estimated resource costs
   * @return weighted total cost
   */
  public double calculateCost(CostEstimate estimate) {
    Objects.requireNonNull(estimate, "Cost estimate must not be null");

    return cpuWeight * estimate.cpuCost() + memoryWeight * estimate.memoryCost();
  }

  private static void validateWeight(double weight, String name) {
    if (!Double.isFinite(weight) || weight < 0.0) {
      throw new IllegalArgumentException(name + " must be finite and non-negative");
    }
  }
}
