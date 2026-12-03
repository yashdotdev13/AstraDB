package io.astradb.sql.statistics;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Statistics describing the data contained in a table.
 *
 * @param rowCount estimated number of rows in the table
 * @param columnStatistics statistics indexed by column name
 */
public record TableStatistics(long rowCount, Map<String, ColumnStatistics> columnStatistics) {

  public TableStatistics {
    if (rowCount < 0) {
      throw new IllegalArgumentException("Row count must not be negative");
    }

    Objects.requireNonNull(columnStatistics, "Column statistics must not be null");

    Map<String, ColumnStatistics> normalizedStatistics = new LinkedHashMap<>();

    columnStatistics.forEach(
        (columnName, statistics) -> {
          Objects.requireNonNull(columnName, "Column name must not be null");
          Objects.requireNonNull(statistics, "Column statistics must not be null");

          if (columnName.isBlank()) {
            throw new IllegalArgumentException("Column name must not be blank");
          }

          if (statistics.nullCount() > rowCount) {
            throw new IllegalArgumentException("Column null count cannot exceed table row count");
          }

          if (statistics.distinctCount() > rowCount - statistics.nullCount()) {
            throw new IllegalArgumentException(
                "Distinct count cannot exceed the number of non-null rows");
          }

          String normalizedName = normalize(columnName);

          if (normalizedStatistics.putIfAbsent(normalizedName, statistics) != null) {
            throw new IllegalArgumentException("Duplicate column statistics: " + columnName);
          }
        });

    columnStatistics = Collections.unmodifiableMap(normalizedStatistics);
  }

  /**
   * Finds statistics for a column using case-insensitive column-name matching.
   *
   * @param columnName column name
   * @return column statistics, if available
   */
  public Optional<ColumnStatistics> findColumnStatistics(String columnName) {
    Objects.requireNonNull(columnName, "Column name must not be null");
    return Optional.ofNullable(columnStatistics.get(normalize(columnName)));
  }

  private static String normalize(String name) {
    return name.toUpperCase(Locale.ROOT);
  }
}
