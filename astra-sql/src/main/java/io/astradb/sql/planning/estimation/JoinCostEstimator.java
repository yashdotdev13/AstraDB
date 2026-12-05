package io.astradb.sql.planning.estimation;

import io.astradb.sql.statistics.TableStatistics;
import java.util.Objects;

/**
 * Estimates the relative CPU and memory costs of physical join algorithms.
 *
 * <p>Costs are expressed in row-equivalent units. They are estimates for comparing execution
 * strategies, not measurements of actual execution time or memory usage.
 */
public final class JoinCostEstimator {

  /**
   * Estimates the cost of a hash join.
   *
   * <p>The right input is materialized into a hash table, while the left input and output are
   * processed incrementally.
   *
   * @param leftRows estimated number of left input rows
   * @param rightRows estimated number of right input rows
   * @param outputRows estimated number of output rows
   * @return estimated CPU and memory costs
   */
  public CostEstimate estimateHashJoin(long leftRows, long rightRows, double outputRows) {

    validateRowCount(leftRows, "Left row count");
    validateRowCount(rightRows, "Right row count");
    validateOutputRows(outputRows);

    double cpuCost = (double) leftRows + rightRows + outputRows;
    double memoryCost = rightRows;

    return new CostEstimate(cpuCost, memoryCost);
  }

  /**
   * Estimates the cost of a nested loop join.
   *
   * <p>Both inputs and the complete output are materialized. Every left-right row pair is evaluated
   * against the join predicate.
   *
   * @param leftRows estimated number of left input rows
   * @param rightRows estimated number of right input rows
   * @param outputRows estimated number of output rows
   * @return estimated CPU and memory costs
   */
  public CostEstimate estimateNestedLoopJoin(long leftRows, long rightRows, double outputRows) {

    validateRowCount(leftRows, "Left row count");
    validateRowCount(rightRows, "Right row count");
    validateOutputRows(outputRows);

    double cpuCost = (double) leftRows * rightRows + outputRows;
    double memoryCost = (double) leftRows + rightRows + outputRows;

    return new CostEstimate(cpuCost, memoryCost);
  }

  /**
   * Estimates an INNER hash join using table statistics.
   *
   * @param left left table statistics
   * @param leftColumn left join column
   * @param right right table statistics
   * @param rightColumn right join column
   * @param cardinalityEstimator estimator used to estimate output cardinality
   * @return estimated CPU and memory costs
   */
  public CostEstimate estimateInnerHashJoin(
      TableStatistics left,
      String leftColumn,
      TableStatistics right,
      String rightColumn,
      CardinalityEstimator cardinalityEstimator) {

    Objects.requireNonNull(left, "Left table statistics must not be null");
    Objects.requireNonNull(right, "Right table statistics must not be null");
    Objects.requireNonNull(cardinalityEstimator, "Cardinality estimator must not be null");

    double outputRows =
        cardinalityEstimator.estimateInnerJoin(left, leftColumn, right, rightColumn);

    return estimateHashJoin(left.rowCount(), right.rowCount(), outputRows);
  }

  /**
   * Estimates an INNER nested loop join using table statistics.
   *
   * @param left left table statistics
   * @param leftColumn left join column
   * @param right right table statistics
   * @param rightColumn right join column
   * @param cardinalityEstimator estimator used to estimate output cardinality
   * @return estimated CPU and memory costs
   */
  public CostEstimate estimateInnerNestedLoopJoin(
      TableStatistics left,
      String leftColumn,
      TableStatistics right,
      String rightColumn,
      CardinalityEstimator cardinalityEstimator) {

    Objects.requireNonNull(left, "Left table statistics must not be null");
    Objects.requireNonNull(right, "Right table statistics must not be null");
    Objects.requireNonNull(cardinalityEstimator, "Cardinality estimator must not be null");

    double outputRows =
        cardinalityEstimator.estimateInnerJoin(left, leftColumn, right, rightColumn);

    return estimateNestedLoopJoin(left.rowCount(), right.rowCount(), outputRows);
  }

  /**
   * Estimates a LEFT nested loop join using table statistics.
   *
   * @param left left table statistics
   * @param leftColumn left join column
   * @param right right table statistics
   * @param rightColumn right join column
   * @param cardinalityEstimator estimator used to estimate output cardinality
   * @return estimated CPU and memory costs
   */
  public CostEstimate estimateLeftNestedLoopJoin(
      TableStatistics left,
      String leftColumn,
      TableStatistics right,
      String rightColumn,
      CardinalityEstimator cardinalityEstimator) {

    Objects.requireNonNull(left, "Left table statistics must not be null");
    Objects.requireNonNull(right, "Right table statistics must not be null");
    Objects.requireNonNull(cardinalityEstimator, "Cardinality estimator must not be null");

    double outputRows = cardinalityEstimator.estimateLeftJoin(left, leftColumn, right, rightColumn);

    return estimateNestedLoopJoin(left.rowCount(), right.rowCount(), outputRows);
  }

  private static void validateRowCount(long rowCount, String name) {
    if (rowCount < 0) {
      throw new IllegalArgumentException(name + " must not be negative");
    }
  }

  private static void validateOutputRows(double outputRows) {
    if (!Double.isFinite(outputRows) || outputRows < 0.0) {
      throw new IllegalArgumentException("Output row count must be finite and non-negative");
    }
  }
}
