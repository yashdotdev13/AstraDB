package io.astradb.queryexecutor.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlColumn;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.transaction.Transaction;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StatisticsCollectorTest {

  private TransactionBackedRelationalTableAccess tableAccess;
  private StatisticsCollector collector;
  private Transaction<String, RelationalRow> transaction;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    tableAccess = mock(TransactionBackedRelationalTableAccess.class);
    collector = new StatisticsCollector(tableAccess);
    transaction = mock(Transaction.class);
  }

  @Test
  void shouldCollectRowCountAndColumnStatistics() {
    SqlTable table = createTable();

    when(tableAccess.scan(transaction, table))
        .thenReturn(
            List.of(
                RelationalRow.of(1, 22, "Alice"),
                RelationalRow.of(2, 25, "Bob"),
                RelationalRow.of(3, 22, "Alice"),
                RelationalRow.of(4, 30, "Charlie")));

    TableStatistics statistics = collector.collect(table, transaction);

    assertEquals(4, statistics.rowCount());

    ColumnStatistics idStats = statistics.findColumnStatistics("id").orElseThrow();
    assertEquals(4, idStats.distinctCount());
    assertEquals(0, idStats.nullCount());
    assertEquals(Optional.of(BigDecimal.ONE), idStats.minValue());
    assertEquals(Optional.of(BigDecimal.valueOf(4)), idStats.maxValue());

    ColumnStatistics ageStats = statistics.findColumnStatistics("age").orElseThrow();
    assertEquals(3, ageStats.distinctCount());
    assertEquals(0, ageStats.nullCount());
    assertEquals(Optional.of(BigDecimal.valueOf(22)), ageStats.minValue());
    assertEquals(Optional.of(BigDecimal.valueOf(30)), ageStats.maxValue());

    ColumnStatistics nameStats = statistics.findColumnStatistics("name").orElseThrow();
    assertEquals(3, nameStats.distinctCount());
    assertEquals(0, nameStats.nullCount());
    assertTrue(nameStats.minValue().isEmpty());
    assertTrue(nameStats.maxValue().isEmpty());
  }

  @Test
  void shouldCountNullValuesSeparately() {
    SqlTable table = createTable();

    when(tableAccess.scan(transaction, table))
        .thenReturn(
            List.of(
                RelationalRow.of(1, 22, "Alice"),
                RelationalRow.of(2, null, "Bob"),
                RelationalRow.of(3, 22, null),
                RelationalRow.of(4, null, null)));

    TableStatistics statistics = collector.collect(table, transaction);

    ColumnStatistics ageStats = statistics.findColumnStatistics("age").orElseThrow();
    assertEquals(1, ageStats.distinctCount());
    assertEquals(2, ageStats.nullCount());

    ColumnStatistics nameStats = statistics.findColumnStatistics("name").orElseThrow();
    assertEquals(2, nameStats.distinctCount());
    assertEquals(2, nameStats.nullCount());
  }

  @Test
  void shouldNormalizeEquivalentNumericValuesForDistinctCount() {
    SqlTable table = new SqlTable("products", List.of(new SqlColumn("price", "DECIMAL", false)));

    when(tableAccess.scan(transaction, table))
        .thenReturn(
            List.of(
                RelationalRow.of(10),
                RelationalRow.of(new BigDecimal("10.0")),
                RelationalRow.of(new BigDecimal("10.00")),
                RelationalRow.of(20)));

    TableStatistics statistics = collector.collect(table, transaction);

    ColumnStatistics priceStats = statistics.findColumnStatistics("price").orElseThrow();

    assertEquals(2, priceStats.distinctCount());
    assertEquals(0, priceStats.nullCount());
    assertEquals(Optional.of(BigDecimal.TEN), priceStats.minValue());
    assertEquals(Optional.of(BigDecimal.valueOf(20)), priceStats.maxValue());
  }

  @Test
  void shouldReturnZeroStatisticsForEmptyTable() {
    SqlTable table = createTable();

    when(tableAccess.scan(transaction, table)).thenReturn(List.of());

    TableStatistics statistics = collector.collect(table, transaction);

    assertEquals(0, statistics.rowCount());

    for (String column : List.of("id", "age", "name")) {
      ColumnStatistics columnStats = statistics.findColumnStatistics(column).orElseThrow();

      assertEquals(0, columnStats.distinctCount());
      assertEquals(0, columnStats.nullCount());
      assertTrue(columnStats.minValue().isEmpty());
      assertTrue(columnStats.maxValue().isEmpty());
    }
  }

  @Test
  void shouldHandleColumnContainingOnlyNullValues() {
    SqlTable table = new SqlTable("users", List.of(new SqlColumn("age", "INTEGER", true)));

    when(tableAccess.scan(transaction, table))
        .thenReturn(List.of(RelationalRow.of((Object) null), RelationalRow.of((Object) null)));

    TableStatistics statistics = collector.collect(table, transaction);

    ColumnStatistics ageStats = statistics.findColumnStatistics("age").orElseThrow();

    assertEquals(0, ageStats.distinctCount());
    assertEquals(2, ageStats.nullCount());
    assertTrue(ageStats.minValue().isEmpty());
    assertTrue(ageStats.maxValue().isEmpty());
  }

  @Test
  void shouldHandleNonFiniteFloatingPointValues() {
    SqlTable table = new SqlTable("measurements", List.of(new SqlColumn("value", "DOUBLE", true)));

    when(tableAccess.scan(transaction, table))
        .thenReturn(
            List.of(
                RelationalRow.of(Double.NaN),
                RelationalRow.of(Double.POSITIVE_INFINITY),
                RelationalRow.of(10.5),
                RelationalRow.of(20.5)));

    TableStatistics statistics = collector.collect(table, transaction);

    ColumnStatistics valueStats = statistics.findColumnStatistics("value").orElseThrow();

    assertEquals(4, valueStats.distinctCount());
    assertEquals(Optional.of(new BigDecimal("10.5")), valueStats.minValue());
    assertEquals(Optional.of(new BigDecimal("20.5")), valueStats.maxValue());
  }

  private SqlTable createTable() {
    return new SqlTable(
        "users",
        List.of(
            new SqlColumn("id", "INTEGER", false),
            new SqlColumn("age", "INTEGER", true),
            new SqlColumn("name", "VARCHAR", true)));
  }
}
