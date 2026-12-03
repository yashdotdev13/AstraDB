package io.astradb.sql.statistics;

import java.util.Optional;

/**
 * Provides table statistics to the query optimizer.
 *
 * <p>Statistics may be approximate or unavailable. Implementations should avoid performing full
 * table scans for every statistics lookup.
 */
public interface StatisticsProvider {

  /**
   * Retrieves statistics for a table.
   *
   * @param tableName table name
   * @return table statistics, or empty when statistics are unavailable
   */
  Optional<TableStatistics> getTableStatistics(String tableName);
}
