package io.astradb.queryexecutor.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlColumn;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.transaction.Transaction;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StatisticsServiceTest {

  private TransactionBackedRelationalTableAccess tableAccess;
  private StatisticsCollector collector;
  private StatisticsCatalog catalog;
  private StatisticsService service;
  private Transaction<String, RelationalRow> transaction;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    tableAccess = mock(TransactionBackedRelationalTableAccess.class);
    collector = new StatisticsCollector(tableAccess);
    catalog = new StatisticsCatalog();
    service = new StatisticsService(collector, catalog);
    transaction = mock(Transaction.class);
  }

  @Test
  void shouldCollectAndPublishTableStatistics() {
    SqlTable table = createTable();

    when(tableAccess.scan(transaction, table))
        .thenReturn(
            List.of(
                RelationalRow.of(1, "Alice"),
                RelationalRow.of(2, "Bob"),
                RelationalRow.of(3, "Alice")));

    TableStatistics result = service.analyzeTable(table, transaction);

    assertEquals(3, result.rowCount());
    assertEquals(2, result.findColumnStatistics("name").orElseThrow().distinctCount());

    assertEquals(result, catalog.getTableStatistics("users").orElseThrow());
  }

  @Test
  void shouldReplacePreviouslyCollectedStatistics() {
    SqlTable table = createTable();

    catalog.updateTableStatistics("users", new TableStatistics(100, Map.of()));

    when(tableAccess.scan(transaction, table))
        .thenReturn(List.of(RelationalRow.of(1, "Alice"), RelationalRow.of(2, "Bob")));

    TableStatistics result = service.analyzeTable(table, transaction);

    assertEquals(2, result.rowCount());
    assertEquals(result, catalog.getTableStatistics("users").orElseThrow());
  }

  @Test
  void shouldPublishStatisticsForEmptyTable() {
    SqlTable table = createTable();

    when(tableAccess.scan(transaction, table)).thenReturn(List.of());

    TableStatistics result = service.analyzeTable(table, transaction);

    assertEquals(0, result.rowCount());
    assertEquals(result, catalog.getTableStatistics("users").orElseThrow());
  }

  @Test
  void shouldRejectNullTable() {
    assertThrows(NullPointerException.class, () -> service.analyzeTable(null, transaction));
  }

  @Test
  void shouldRejectNullTransaction() {
    assertThrows(NullPointerException.class, () -> service.analyzeTable(createTable(), null));
  }

  private SqlTable createTable() {
    return new SqlTable(
        "users",
        List.of(new SqlColumn("id", "INTEGER", false), new SqlColumn("name", "VARCHAR", true)));
  }
}
