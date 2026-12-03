package io.astradb.sql.statistics;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

/**
 * Statistics describing the values stored in a table column.
 *
 * @param distinctCount number of distinct non-null values
 * @param nullCount number of null values
 * @param minValue minimum numeric value, when available
 * @param maxValue maximum numeric value, when available
 */
public record ColumnStatistics(
    long distinctCount,
    long nullCount,
    Optional<BigDecimal> minValue,
    Optional<BigDecimal> maxValue) {

  public ColumnStatistics {
    if (distinctCount < 0) {
      throw new IllegalArgumentException("Distinct count must not be negative");
    }

    if (nullCount < 0) {
      throw new IllegalArgumentException("Null count must not be negative");
    }

    Objects.requireNonNull(minValue, "Minimum value must not be null");
    Objects.requireNonNull(maxValue, "Maximum value must not be null");

    if (minValue.isPresent() != maxValue.isPresent()) {
      throw new IllegalArgumentException(
          "Minimum and maximum values must either both be present or both be absent");
    }

    if (minValue.isPresent() && minValue.get().compareTo(maxValue.get()) > 0) {
      throw new IllegalArgumentException("Minimum value cannot exceed maximum value");
    }

    if (distinctCount == 0 && minValue.isPresent()) {
      throw new IllegalArgumentException(
          "Minimum and maximum values cannot exist when distinct count is zero");
    }
  }

  /** Creates statistics without numeric range information. */
  public ColumnStatistics(long distinctCount, long nullCount) {
    this(distinctCount, nullCount, Optional.empty(), Optional.empty());
  }

  /** Creates statistics with numeric range information. */
  public ColumnStatistics(
      long distinctCount, long nullCount, BigDecimal minValue, BigDecimal maxValue) {
    this(
        distinctCount,
        nullCount,
        Optional.of(Objects.requireNonNull(minValue)),
        Optional.of(Objects.requireNonNull(maxValue)));
  }
}
