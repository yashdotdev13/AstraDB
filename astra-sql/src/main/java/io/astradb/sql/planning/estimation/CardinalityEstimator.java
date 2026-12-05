package io.astradb.sql.planning.estimation;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.StatisticsProvider;
import io.astradb.sql.statistics.TableStatistics;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Estimates the number of rows produced by basic filter predicates and joins.
 *
 * <p>Estimates are approximate and assume uniform value distribution when column statistics are
 * available.
 */
public final class CardinalityEstimator {

  private final double defaultEqualitySelectivity;
  private final double defaultNullSelectivity;
  private final double defaultJoinSelectivity;
  private final StatisticsProvider statisticsProvider;

  public CardinalityEstimator() {
    this(0.1, 0.1, 0.1, null);
  }

  public CardinalityEstimator(double defaultEqualitySelectivity, double defaultNullSelectivity) {
    this(defaultEqualitySelectivity, defaultNullSelectivity, 0.1, null);
  }

  public CardinalityEstimator(
      double defaultEqualitySelectivity,
      double defaultNullSelectivity,
      double defaultJoinSelectivity) {

    this(defaultEqualitySelectivity, defaultNullSelectivity, defaultJoinSelectivity, null);
  }

  public CardinalityEstimator(StatisticsProvider statisticsProvider) {
    this(0.1, 0.1, 0.1, statisticsProvider);
  }

  public CardinalityEstimator(
      double defaultEqualitySelectivity,
      double defaultNullSelectivity,
      double defaultJoinSelectivity,
      StatisticsProvider statisticsProvider) {

    validateSelectivity(defaultEqualitySelectivity, "Equality selectivity");
    validateSelectivity(defaultNullSelectivity, "Null selectivity");
    validateSelectivity(defaultJoinSelectivity, "Join selectivity");

    this.defaultEqualitySelectivity = defaultEqualitySelectivity;
    this.defaultNullSelectivity = defaultNullSelectivity;
    this.defaultJoinSelectivity = defaultJoinSelectivity;
    this.statisticsProvider = statisticsProvider;
  }

  /**
   * Estimates rows matching an equality predicate.
   *
   * <p>When column statistics are unavailable, the configured default selectivity is used.
   *
   * @param tableStatistics table statistics
   * @param columnName column used in the equality predicate
   * @return estimated matching row count
   */
  public double estimateEqualityFilter(TableStatistics tableStatistics, String columnName) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    Optional<ColumnStatistics> columnStatistics = tableStatistics.findColumnStatistics(columnName);

    if (columnStatistics.isEmpty()) {
      return tableStatistics.rowCount() * defaultEqualitySelectivity;
    }

    ColumnStatistics statistics = columnStatistics.get();

    if (statistics.distinctCount() == 0) {
      return 0.0;
    }

    long nonNullRows = tableStatistics.rowCount() - statistics.nullCount();

    return (double) nonNullRows / statistics.distinctCount();
  }

  /**
   * Estimates rows matching an IS NULL predicate.
   *
   * @param tableStatistics table statistics
   * @param columnName column used in the predicate
   * @return estimated matching row count
   */
  public double estimateIsNullFilter(TableStatistics tableStatistics, String columnName) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    Optional<ColumnStatistics> columnStatistics = tableStatistics.findColumnStatistics(columnName);

    if (columnStatistics.isEmpty()) {
      return tableStatistics.rowCount() * defaultNullSelectivity;
    }

    return columnStatistics.get().nullCount();
  }

  /** Estimates rows matching a numeric greater-than predicate. */
  public double estimateGreaterThanFilter(
      TableStatistics tableStatistics, String columnName, BigDecimal value) {

    return estimateNumericRange(tableStatistics, columnName, value, null, false);
  }

  /** Estimates rows matching a numeric less-than predicate. */
  public double estimateLessThanFilter(
      TableStatistics tableStatistics, String columnName, BigDecimal value) {

    return estimateNumericRange(tableStatistics, columnName, null, value, false);
  }

  /** Estimates rows matching a numeric BETWEEN predicate. */
  public double estimateBetweenFilter(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal lowerBound,
      BigDecimal upperBound) {

    Objects.requireNonNull(lowerBound, "Lower bound must not be null");
    Objects.requireNonNull(upperBound, "Upper bound must not be null");

    if (lowerBound.compareTo(upperBound) > 0) {
      throw new IllegalArgumentException("Lower bound cannot exceed upper bound");
    }

    return estimateNumericRange(tableStatistics, columnName, lowerBound, upperBound, true);
  }

  private double estimateNumericRange(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal lowerBound,
      BigDecimal upperBound,
      boolean between) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    Optional<ColumnStatistics> optionalStatistics =
        tableStatistics.findColumnStatistics(columnName);

    if (optionalStatistics.isEmpty() || optionalStatistics.get().minValue().isEmpty()) {
      return tableStatistics.rowCount() * defaultEqualitySelectivity;
    }

    ColumnStatistics statistics = optionalStatistics.get();

    if (statistics.distinctCount() == 0) {
      return 0.0;
    }

    BigDecimal min = statistics.minValue().orElseThrow();
    BigDecimal max = statistics.maxValue().orElseThrow();

    long nonNullRows = tableStatistics.rowCount() - statistics.nullCount();

    // Handle columns where every non-null value is identical.
    if (min.compareTo(max) == 0) {
      if (between) {
        return min.compareTo(lowerBound) >= 0 && min.compareTo(upperBound) <= 0 ? nonNullRows : 0.0;
      }

      if (lowerBound != null) {
        return min.compareTo(lowerBound) > 0 ? nonNullRows : 0.0;
      }

      return max.compareTo(upperBound) < 0 ? nonNullRows : 0.0;
    }

    // BETWEEN is inclusive. Equal bounds behave like an equality predicate.
    if (between && lowerBound.compareTo(upperBound) == 0) {
      if (lowerBound.compareTo(min) < 0 || lowerBound.compareTo(max) > 0) {
        return 0.0;
      }

      return nonNullRows / (double) statistics.distinctCount();
    }

    double totalRange = max.subtract(min).doubleValue();

    double selectivity;

    if (between) {
      BigDecimal effectiveLower = lowerBound.max(min);
      BigDecimal effectiveUpper = upperBound.min(max);

      if (effectiveLower.compareTo(effectiveUpper) > 0) {
        return 0.0;
      }

      selectivity = effectiveUpper.subtract(effectiveLower).doubleValue() / totalRange;
    } else if (lowerBound != null) {
      if (lowerBound.compareTo(max) >= 0) {
        return 0.0;
      }

      if (lowerBound.compareTo(min) < 0) {
        return 1.0;
      }

      selectivity = max.subtract(lowerBound).doubleValue() / totalRange;
    } else {
      if (upperBound.compareTo(min) <= 0) {
        return 0.0;
      }

      if (upperBound.compareTo(max) > 0) {
        return 1.0;
      }

      selectivity = upperBound.subtract(min).doubleValue() / totalRange;
    }

    return Math.max(0.0, Math.min(nonNullRows, nonNullRows * selectivity));
  }

  public double estimateAndFilter(
      TableStatistics tableStatistics, double firstPredicateRows, double secondPredicateRows) {

    validatePredicateEstimates(tableStatistics, firstPredicateRows, secondPredicateRows);

    long totalRows = tableStatistics.rowCount();

    if (totalRows == 0) {
      return 0.0;
    }

    return (firstPredicateRows * secondPredicateRows) / totalRows;
  }

  public double estimateOrFilter(
      TableStatistics tableStatistics, double firstPredicateRows, double secondPredicateRows) {

    validatePredicateEstimates(tableStatistics, firstPredicateRows, secondPredicateRows);

    long totalRows = tableStatistics.rowCount();

    if (totalRows == 0) {
      return 0.0;
    }

    double intersection = (firstPredicateRows * secondPredicateRows) / totalRows;

    double union = firstPredicateRows + secondPredicateRows - intersection;

    return Math.max(0.0, Math.min(totalRows, union));
  }

  private void validatePredicateEstimates(
      TableStatistics tableStatistics, double firstPredicateRows, double secondPredicateRows) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");

    long totalRows = tableStatistics.rowCount();

    if (!Double.isFinite(firstPredicateRows)
        || !Double.isFinite(secondPredicateRows)
        || firstPredicateRows < 0
        || secondPredicateRows < 0
        || firstPredicateRows > totalRows
        || secondPredicateRows > totalRows) {
      throw new IllegalArgumentException(
          "Predicate estimates must be finite and between zero and total table rows");
    }
  }

  public double estimateAndRangeFilter(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal firstLowerBound,
      BigDecimal firstUpperBound,
      BigDecimal secondLowerBound,
      BigDecimal secondUpperBound) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    // Intersection uses the more restrictive lower and upper bounds.
    BigDecimal effectiveLower =
        firstLowerBound == null
            ? secondLowerBound
            : secondLowerBound == null ? firstLowerBound : firstLowerBound.max(secondLowerBound);

    BigDecimal effectiveUpper =
        firstUpperBound == null
            ? secondUpperBound
            : secondUpperBound == null ? firstUpperBound : firstUpperBound.min(secondUpperBound);

    // No overlap between the two ranges.
    if (effectiveLower != null
        && effectiveUpper != null
        && effectiveLower.compareTo(effectiveUpper) > 0) {
      return 0.0;
    }

    // Both ranges are unbounded: all non-null values satisfy them.
    if (effectiveLower == null && effectiveUpper == null) {
      return tableStatistics
          .findColumnStatistics(columnName)
          .map(stats -> (double) (tableStatistics.rowCount() - stats.nullCount()))
          .orElse((double) tableStatistics.rowCount());
    }

    // Both bounds exist: estimate the intersection as BETWEEN.
    if (effectiveLower != null && effectiveUpper != null) {
      return estimateBetweenFilter(tableStatistics, columnName, effectiveLower, effectiveUpper);
    }

    // Only a lower bound exists: estimate greater-than.
    if (effectiveLower != null) {
      return estimateGreaterThanFilter(tableStatistics, columnName, effectiveLower);
    }

    // Only an upper bound exists: estimate less-than.
    return estimateLessThanFilter(tableStatistics, columnName, effectiveUpper);
  }

  public double estimateOrRangeFilter(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal firstLowerBound,
      BigDecimal firstUpperBound,
      BigDecimal secondLowerBound,
      BigDecimal secondUpperBound) {

    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    Optional<ColumnStatistics> optionalStatistics =
        tableStatistics.findColumnStatistics(columnName);

    if (optionalStatistics.isEmpty() || optionalStatistics.get().minValue().isEmpty()) {
      return tableStatistics.rowCount() * defaultEqualitySelectivity;
    }

    ColumnStatistics statistics = optionalStatistics.get();

    long nonNullRows = tableStatistics.rowCount() - statistics.nullCount();

    if (statistics.distinctCount() == 0) {
      return 0.0;
    }

    BigDecimal min = statistics.minValue().orElseThrow();
    BigDecimal max = statistics.maxValue().orElseThrow();

    // Clamp both ranges to the actual column domain.
    BigDecimal firstEffectiveLower = firstLowerBound == null ? min : firstLowerBound.max(min);

    BigDecimal firstEffectiveUpper = firstUpperBound == null ? max : firstUpperBound.min(max);

    BigDecimal secondEffectiveLower = secondLowerBound == null ? min : secondLowerBound.max(min);

    BigDecimal secondEffectiveUpper = secondUpperBound == null ? max : secondUpperBound.min(max);

    // Calculate the estimated width of each range.
    double totalRange = max.subtract(min).doubleValue();

    if (totalRange == 0.0) {
      boolean firstMatches = firstEffectiveLower.compareTo(firstEffectiveUpper) <= 0;

      boolean secondMatches = secondEffectiveLower.compareTo(secondEffectiveUpper) <= 0;

      return firstMatches || secondMatches ? nonNullRows : 0.0;
    }

    double firstWidth =
        Math.max(0.0, firstEffectiveUpper.subtract(firstEffectiveLower).doubleValue());

    double secondWidth =
        Math.max(0.0, secondEffectiveUpper.subtract(secondEffectiveLower).doubleValue());

    // Calculate the intersection to avoid double-counting.
    BigDecimal intersectionLower = firstEffectiveLower.max(secondEffectiveLower);

    BigDecimal intersectionUpper = firstEffectiveUpper.min(secondEffectiveUpper);

    double intersectionWidth =
        intersectionLower.compareTo(intersectionUpper) > 0
            ? 0.0
            : intersectionUpper.subtract(intersectionLower).doubleValue();

    double unionWidth = firstWidth + secondWidth - intersectionWidth;

    double selectivity = unionWidth / totalRange;

    return Math.max(0.0, Math.min(nonNullRows, nonNullRows * selectivity));
  }

  private double estimateRangeForUnion(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal lowerBound,
      BigDecimal upperBound) {

    if (lowerBound != null && upperBound != null) {
      return estimateBetweenFilter(tableStatistics, columnName, lowerBound, upperBound);
    }

    if (lowerBound != null) {
      return estimateGreaterThanFilter(tableStatistics, columnName, lowerBound);
    }

    if (upperBound != null) {
      return estimateLessThanFilter(tableStatistics, columnName, upperBound);
    }

    return tableStatistics.rowCount();
  }

  private double estimateSingleRange(
      TableStatistics tableStatistics,
      String columnName,
      BigDecimal lowerBound,
      BigDecimal upperBound) {

    if (lowerBound != null && upperBound != null) {
      if (lowerBound.compareTo(upperBound) > 0) {
        return 0.0;
      }

      return estimateBetweenFilter(tableStatistics, columnName, lowerBound, upperBound);
    }

    if (lowerBound != null) {
      return estimateGreaterThanFilter(tableStatistics, columnName, lowerBound);
    }

    if (upperBound != null) {
      return estimateLessThanFilter(tableStatistics, columnName, upperBound);
    }

    return tableStatistics.rowCount();
  }

  /**
   * Estimates the number of rows produced by an INNER equi-join.
   *
   * <p>Uses non-null row counts and the maximum distinct-value count of the two join columns.
   * Assumes uniform value distribution and that the smaller distinct-value domain is contained in
   * the larger domain.
   *
   * <p>When statistics for either join column are unavailable, the configured default join
   * selectivity is applied to the Cartesian product of the two tables.
   *
   * @param leftStatistics statistics for the left table
   * @param leftColumn join column in the left table
   * @param rightStatistics statistics for the right table
   * @param rightColumn join column in the right table
   * @return estimated number of rows produced by the INNER JOIN
   */
  public double estimateInnerJoin(
      TableStatistics leftStatistics,
      String leftColumn,
      TableStatistics rightStatistics,
      String rightColumn) {

    Objects.requireNonNull(leftStatistics, "Left table statistics must not be null");
    Objects.requireNonNull(rightStatistics, "Right table statistics must not be null");
    Objects.requireNonNull(leftColumn, "Left join column must not be null");
    Objects.requireNonNull(rightColumn, "Right join column must not be null");

    Optional<ColumnStatistics> leftColumnStatistics =
        leftStatistics.findColumnStatistics(leftColumn);
    Optional<ColumnStatistics> rightColumnStatistics =
        rightStatistics.findColumnStatistics(rightColumn);

    if (leftColumnStatistics.isEmpty() || rightColumnStatistics.isEmpty()) {
      return (double) leftStatistics.rowCount()
          * rightStatistics.rowCount()
          * defaultJoinSelectivity;
    }

    ColumnStatistics leftStats = leftColumnStatistics.get();
    ColumnStatistics rightStats = rightColumnStatistics.get();

    if (leftStats.distinctCount() == 0 || rightStats.distinctCount() == 0) {
      return 0.0;
    }

    long leftNonNullRows = leftStatistics.rowCount() - leftStats.nullCount();
    long rightNonNullRows = rightStatistics.rowCount() - rightStats.nullCount();

    long maxDistinctCount = Math.max(leftStats.distinctCount(), rightStats.distinctCount());

    return ((double) leftNonNullRows * rightNonNullRows) / maxDistinctCount;
  }

  /**
   * Estimates the number of rows produced by a LEFT equi-join.
   *
   * <p>The estimate includes both matching rows and unmatched rows from the left table.
   *
   * <p>When both column statistics are available, the estimated fraction of matching left-side
   * distinct values is based on the ratio of right-side distinct values to left-side distinct
   * values. This assumes uniform distribution and containment of the smaller distinct-value domain
   * in the larger domain.
   *
   * <p>When either column's statistics are unavailable, the INNER JOIN fallback estimate is used,
   * with the result bounded below by the left table's row count.
   *
   * @param leftStatistics statistics for the left table
   * @param leftColumn join column in the left table
   * @param rightStatistics statistics for the right table
   * @param rightColumn join column in the right table
   * @return estimated number of rows produced by the LEFT JOIN
   */
  public double estimateLeftJoin(
      TableStatistics leftStatistics,
      String leftColumn,
      TableStatistics rightStatistics,
      String rightColumn) {

    Objects.requireNonNull(leftStatistics, "Left table statistics must not be null");
    Objects.requireNonNull(rightStatistics, "Right table statistics must not be null");
    Objects.requireNonNull(leftColumn, "Left join column must not be null");
    Objects.requireNonNull(rightColumn, "Right join column must not be null");

    Optional<ColumnStatistics> leftColumnStatistics =
        leftStatistics.findColumnStatistics(leftColumn);
    Optional<ColumnStatistics> rightColumnStatistics =
        rightStatistics.findColumnStatistics(rightColumn);

    double innerJoinRows =
        estimateInnerJoin(leftStatistics, leftColumn, rightStatistics, rightColumn);

    if (leftColumnStatistics.isEmpty() || rightColumnStatistics.isEmpty()) {
      return Math.max(leftStatistics.rowCount(), innerJoinRows);
    }

    ColumnStatistics leftStats = leftColumnStatistics.get();
    ColumnStatistics rightStats = rightColumnStatistics.get();

    long leftRowCount = leftStatistics.rowCount();

    if (leftRowCount == 0) {
      return 0.0;
    }

    if (leftStats.distinctCount() == 0 || rightStats.distinctCount() == 0) {
      return leftRowCount;
    }

    long leftNonNullRows = leftRowCount - leftStats.nullCount();

    double matchingKeyFraction =
        Math.min(1.0, (double) rightStats.distinctCount() / leftStats.distinctCount());

    double matchedLeftRows = leftNonNullRows * matchingKeyFraction;

    double unmatchedLeftRows = leftRowCount - matchedLeftRows;

    return innerJoinRows + unmatchedLeftRows;
  }

  /**
   * Estimates an equality filter using statistics retrieved from the configured provider.
   *
   * @param tableName table name
   * @param columnName column name
   * @return estimated rows, or empty when table statistics are unavailable
   */
  public OptionalDouble estimateEqualityFilter(String tableName, String columnName) {

    Objects.requireNonNull(tableName, "Table name must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    if (statisticsProvider == null) {
      return OptionalDouble.empty();
    }

    return statisticsProvider
        .getTableStatistics(tableName)
        .map(statistics -> OptionalDouble.of(estimateEqualityFilter(statistics, columnName)))
        .orElseGet(OptionalDouble::empty);
  }

  /**
   * Estimates an IS NULL filter using statistics retrieved from the configured provider.
   *
   * @param tableName table name
   * @param columnName column name
   * @return estimated rows, or empty when table statistics are unavailable
   */
  public OptionalDouble estimateIsNullFilter(String tableName, String columnName) {

    Objects.requireNonNull(tableName, "Table name must not be null");
    Objects.requireNonNull(columnName, "Column name must not be null");

    if (statisticsProvider == null) {
      return OptionalDouble.empty();
    }

    return statisticsProvider
        .getTableStatistics(tableName)
        .map(statistics -> OptionalDouble.of(estimateIsNullFilter(statistics, columnName)))
        .orElseGet(OptionalDouble::empty);
  }

  private static void validateSelectivity(double selectivity, String name) {
    if (!Double.isFinite(selectivity) || selectivity < 0.0 || selectivity > 1.0) {
      throw new IllegalArgumentException(name + " must be between 0.0 and 1.0");
    }
  }
}
