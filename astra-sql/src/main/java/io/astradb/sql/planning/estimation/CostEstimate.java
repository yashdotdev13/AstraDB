package io.astradb.sql.planning.estimation;

/**
 * Represents the estimated resource cost of a query operation.
 *
 * @param cpuCost estimated CPU cost in relative units
 * @param memoryCost estimated memory cost in relative units
 */
public record CostEstimate(double cpuCost, double memoryCost) {

  public CostEstimate {
    validateCost(cpuCost, "CPU cost");
    validateCost(memoryCost, "Memory cost");
  }

  private static void validateCost(double cost, String name) {
    if (!Double.isFinite(cost) || cost < 0.0) {
      throw new IllegalArgumentException(name + " must be finite and non-negative");
    }
  }
}
