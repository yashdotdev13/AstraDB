package io.astradb.sql.statistics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ColumnStatisticsTest {

  @Test
  void shouldCreateColumnStatistics() {
    ColumnStatistics statistics = new ColumnStatistics(100, 10);

    assertEquals(100, statistics.distinctCount());
    assertEquals(10, statistics.nullCount());
  }

  @Test
  void shouldAllowZeroStatistics() {
    ColumnStatistics statistics = new ColumnStatistics(0, 0);

    assertEquals(0, statistics.distinctCount());
    assertEquals(0, statistics.nullCount());
  }

  @Test
  void shouldRejectNegativeDistinctCount() {
    assertThrows(IllegalArgumentException.class, () -> new ColumnStatistics(-1, 0));
  }

  @Test
  void shouldRejectNegativeNullCount() {
    assertThrows(IllegalArgumentException.class, () -> new ColumnStatistics(0, -1));
  }
}
