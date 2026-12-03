package io.astradb.sql.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TableStatisticsTest {

  @Test
  void shouldCreateTableStatistics() {
    Map<String, ColumnStatistics> columns = new LinkedHashMap<>();
    columns.put("id", new ColumnStatistics(100, 0));
    columns.put("department", new ColumnStatistics(5, 10));

    TableStatistics statistics = new TableStatistics(100, columns);

    assertEquals(100, statistics.rowCount());
    assertEquals(new ColumnStatistics(100, 0), statistics.findColumnStatistics("id").orElseThrow());
    assertEquals(
        new ColumnStatistics(5, 10), statistics.findColumnStatistics("department").orElseThrow());
  }

  @Test
  void shouldSupportCaseInsensitiveColumnLookup() {
    TableStatistics statistics =
        new TableStatistics(100, Map.of("department", new ColumnStatistics(5, 10)));

    assertTrue(statistics.findColumnStatistics("DEPARTMENT").isPresent());
    assertTrue(statistics.findColumnStatistics("Department").isPresent());
  }

  @Test
  void shouldReturnEmptyWhenColumnStatisticsAreUnavailable() {
    TableStatistics statistics = new TableStatistics(100, Map.of());

    assertFalse(statistics.findColumnStatistics("unknown").isPresent());
  }

  @Test
  void shouldRejectNegativeRowCount() {
    assertThrows(IllegalArgumentException.class, () -> new TableStatistics(-1, Map.of()));
  }

  @Test
  void shouldRejectNullColumnStatisticsMap() {
    assertThrows(NullPointerException.class, () -> new TableStatistics(100, null));
  }

  @Test
  void shouldRejectNullColumnName() {
    Map<String, ColumnStatistics> columns = new LinkedHashMap<>();
    columns.put(null, new ColumnStatistics(5, 0));

    assertThrows(NullPointerException.class, () -> new TableStatistics(100, columns));
  }

  @Test
  void shouldRejectNullColumnStatistics() {
    Map<String, ColumnStatistics> columns = new LinkedHashMap<>();
    columns.put("id", null);

    assertThrows(NullPointerException.class, () -> new TableStatistics(100, columns));
  }

  @Test
  void shouldRejectBlankColumnName() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TableStatistics(100, Map.of(" ", new ColumnStatistics(5, 0))));
  }

  @Test
  void shouldRejectNullCountGreaterThanRowCount() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TableStatistics(10, Map.of("department", new ColumnStatistics(0, 11))));
  }

  @Test
  void shouldRejectDistinctCountGreaterThanNonNullRows() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TableStatistics(10, Map.of("department", new ColumnStatistics(6, 5))));
  }

  @Test
  void shouldRejectDuplicateColumnNamesIgnoringCase() {
    Map<String, ColumnStatistics> columns = new LinkedHashMap<>();
    columns.put("department", new ColumnStatistics(5, 0));
    columns.put("DEPARTMENT", new ColumnStatistics(5, 0));

    assertThrows(IllegalArgumentException.class, () -> new TableStatistics(100, columns));
  }

  @Test
  void shouldNormalizeColumnNames() {
    TableStatistics statistics =
        new TableStatistics(100, Map.of("Department", new ColumnStatistics(5, 0)));

    assertTrue(statistics.columnStatistics().containsKey("DEPARTMENT"));
  }

  @Test
  void shouldExposeImmutableColumnStatistics() {
    Map<String, ColumnStatistics> columns = new LinkedHashMap<>();
    columns.put("id", new ColumnStatistics(100, 0));

    TableStatistics statistics = new TableStatistics(100, columns);

    columns.put("name", new ColumnStatistics(100, 0));

    assertFalse(statistics.findColumnStatistics("name").isPresent());

    assertThrows(
        UnsupportedOperationException.class,
        () -> statistics.columnStatistics().put("name", new ColumnStatistics(100, 0)));
  }
}
