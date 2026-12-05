package io.astradb.queryexecutor.statistics;

import io.astradb.sql.statistics.StatisticsProvider;
import io.astradb.sql.statistics.TableStatistics;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory catalog for table statistics.
 *
 * <p>The catalog stores the latest collected statistics for each table and exposes them through the
 * StatisticsProvider contract.
 */
public final class StatisticsCatalog implements StatisticsProvider {

  private final ConcurrentMap<String, TableStatistics> statistics = new ConcurrentHashMap<>();

  /**
   * Stores or replaces the statistics for a table.
   *
   * @param tableName table name
   * @param tableStatistics collected table statistics
   */
  public void updateTableStatistics(String tableName, TableStatistics tableStatistics) {
    Objects.requireNonNull(tableStatistics, "Table statistics must not be null");
    statistics.put(normalizeTableName(tableName), tableStatistics);
  }

  /**
   * Returns the latest statistics available for a table.
   *
   * @param tableName table name
   * @return optional table statistics
   */
  @Override
  public Optional<TableStatistics> getTableStatistics(String tableName) {
    return Optional.ofNullable(statistics.get(normalizeTableName(tableName)));
  }

  /**
   * Removes statistics for a table.
   *
   * @param tableName table name
   * @return true if statistics were removed
   */
  public boolean removeTableStatistics(String tableName) {
    return statistics.remove(normalizeTableName(tableName)) != null;
  }

  /** Removes all collected statistics. */
  public void clear() {
    statistics.clear();
  }

  private String normalizeTableName(String tableName) {
    Objects.requireNonNull(tableName, "Table name must not be null");

    if (tableName.isBlank()) {
      throw new IllegalArgumentException("Table name must not be blank");
    }

    return tableName.trim().toUpperCase(Locale.ROOT);
  }
}
