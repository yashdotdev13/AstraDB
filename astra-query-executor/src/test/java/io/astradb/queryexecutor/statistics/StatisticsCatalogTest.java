package io.astradb.queryexecutor.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StatisticsCatalogTest {

  private StatisticsCatalog catalog;

  @BeforeEach
  void setUp() {
    catalog = new StatisticsCatalog();
  }

  @Test
  void shouldStoreAndRetrieveTableStatistics() {
    TableStatistics expected = createStatistics(100);

    catalog.updateTableStatistics("users", expected);

    assertEquals(Optional.of(expected), catalog.getTableStatistics("users"));
  }

  @Test
  void shouldRetrieveStatisticsCaseInsensitively() {
    TableStatistics expected = createStatistics(100);

    catalog.updateTableStatistics("Users", expected);

    assertEquals(Optional.of(expected), catalog.getTableStatistics("users"));
    assertEquals(Optional.of(expected), catalog.getTableStatistics("USERS"));
  }

  @Test
  void shouldReplaceExistingTableStatistics() {
    TableStatistics initial = createStatistics(100);
    TableStatistics updated = createStatistics(200);

    catalog.updateTableStatistics("users", initial);
    catalog.updateTableStatistics("users", updated);

    assertEquals(Optional.of(updated), catalog.getTableStatistics("users"));
  }

  @Test
  void shouldReturnEmptyWhenStatisticsDoNotExist() {
    assertTrue(catalog.getTableStatistics("users").isEmpty());
  }

  @Test
  void shouldRemoveTableStatistics() {
    catalog.updateTableStatistics("users", createStatistics(100));

    assertTrue(catalog.removeTableStatistics("users"));
    assertTrue(catalog.getTableStatistics("users").isEmpty());
  }

  @Test
  void shouldReturnFalseWhenRemovingNonExistingStatistics() {
    assertFalse(catalog.removeTableStatistics("users"));
  }

  @Test
  void shouldClearAllStatistics() {
    catalog.updateTableStatistics("users", createStatistics(100));
    catalog.updateTableStatistics("orders", createStatistics(200));

    catalog.clear();

    assertTrue(catalog.getTableStatistics("users").isEmpty());
    assertTrue(catalog.getTableStatistics("orders").isEmpty());
  }

  @Test
  void shouldRejectNullTableName() {
    assertThrows(NullPointerException.class, () -> catalog.getTableStatistics(null));
  }

  @Test
  void shouldRejectBlankTableName() {
    assertThrows(IllegalArgumentException.class, () -> catalog.getTableStatistics("  "));
  }

  @Test
  void shouldRejectNullStatistics() {
    assertThrows(NullPointerException.class, () -> catalog.updateTableStatistics("users", null));
  }

  private TableStatistics createStatistics(long rowCount) {
    return new TableStatistics(
        rowCount, Map.of("id", new ColumnStatistics(Math.min(rowCount, 10), 0)));
  }
}
