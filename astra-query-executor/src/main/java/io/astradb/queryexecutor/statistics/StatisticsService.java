package io.astradb.queryexecutor.statistics;

import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.transaction.Transaction;
import java.util.Objects;

/** Coordinates table statistics collection and catalog updates. */
public final class StatisticsService {

  private final StatisticsCollector collector;
  private final StatisticsCatalog catalog;

  public StatisticsService(StatisticsCollector collector, StatisticsCatalog catalog) {
    this.collector = Objects.requireNonNull(collector, "Statistics collector must not be null");
    this.catalog = Objects.requireNonNull(catalog, "Statistics catalog must not be null");
  }

  /**
   * Collects and publishes statistics for a table.
   *
   * <p>The supplied transaction must represent a committed, consistent view without
   * transaction-local pending mutations. The caller is responsible for providing such a
   * transaction.
   *
   * @param table table metadata
   * @param transaction transaction providing the table snapshot
   * @return collected statistics
   */
  public TableStatistics analyzeTable(
      SqlTable table, Transaction<String, RelationalRow> transaction) {

    Objects.requireNonNull(table, "Table must not be null");
    Objects.requireNonNull(transaction, "Transaction must not be null");

    TableStatistics statistics = collector.collect(table, transaction);
    catalog.updateTableStatistics(table.name(), statistics);

    return statistics;
  }
}
