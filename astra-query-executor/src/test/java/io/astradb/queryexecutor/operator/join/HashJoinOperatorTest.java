package io.astradb.queryexecutor.operator.join;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.astradb.queryexecutor.operator.PhysicalOperator;
import io.astradb.queryexecutor.operator.RowIterator;
import io.astradb.sql.model.RelationalRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class HashJoinOperatorTest {

  // ---------------------------------------------------------------------------
  // Single-column INNER HASH JOIN tests
  // ---------------------------------------------------------------------------

  @Test
  void shouldReturnMatchingRows() {
    var left = rows(RelationalRow.of(1, "Alice"), RelationalRow.of(2, "Bob"));
    var right = rows(RelationalRow.of(1, "Order-A"), RelationalRow.of(2, "Order-B"));

    List<RelationalRow> result = execute(left, right);

    assertEquals(
        List.of(
            RelationalRow.of(1, "Alice", 1, "Order-A"), RelationalRow.of(2, "Bob", 2, "Order-B")),
        result);
  }

  @Test
  void shouldReturnMultipleMatchesForDuplicateKeys() {
    var left = rows(RelationalRow.of(1, "Alice"));
    var right =
        rows(
            RelationalRow.of(1, "Order-A"),
            RelationalRow.of(1, "Order-B"),
            RelationalRow.of(2, "Order-C"));

    List<RelationalRow> result = execute(left, right);

    assertEquals(
        List.of(
            RelationalRow.of(1, "Alice", 1, "Order-A"), RelationalRow.of(1, "Alice", 1, "Order-B")),
        result);
  }

  @Test
  void shouldReturnEmptyResultWhenThereAreNoMatches() {
    var left = rows(RelationalRow.of(1, "Alice"));
    var right = rows(RelationalRow.of(99, "Order-A"));

    assertEquals(List.of(), execute(left, right));
  }

  @Test
  void shouldReturnEmptyResultWhenLeftInputIsEmpty() {
    var left = rows();
    var right = rows(RelationalRow.of(1, "Order-A"));

    assertEquals(List.of(), execute(left, right));
  }

  @Test
  void shouldReturnEmptyResultWhenRightInputIsEmpty() {
    var left = rows(RelationalRow.of(1, "Alice"));
    var right = rows();

    assertEquals(List.of(), execute(left, right));
  }

  @Test
  void shouldNotMatchNullJoinKeys() {
    var left = rows(RelationalRow.of(null, "Alice"));
    var right = rows(RelationalRow.of(null, "Order-A"));

    assertEquals(List.of(), execute(left, right));
  }

  @Test
  void shouldMatchEquivalentNumericKeys() {
    var left = rows(RelationalRow.of(10, "Alice"));
    var right = rows(RelationalRow.of(new BigDecimal("10.0"), "Order-A"));

    List<RelationalRow> result = execute(left, right);

    assertEquals(1, result.size());
    assertEquals("Alice", result.get(0).getValue(1));
    assertEquals("Order-A", result.get(0).getValue(3));
  }

  @Test
  void shouldRejectOpeningOperatorMoreThanOnce() {
    HashJoinOperator operator =
        new HashJoinOperator(
            rows(RelationalRow.of(1)),
            rows(RelationalRow.of(1)),
            row -> row.getValue(0),
            row -> row.getValue(0));

    try {
      operator.open();

      assertThrows(IllegalStateException.class, operator::open);
    } finally {
      operator.close();
    }
  }

  @Test
  void shouldRejectOpeningClosedOperator() {
    HashJoinOperator operator =
        new HashJoinOperator(
            rows(RelationalRow.of(1)),
            rows(RelationalRow.of(1)),
            row -> row.getValue(0),
            row -> row.getValue(0));

    operator.close();

    assertThrows(IllegalStateException.class, operator::open);
  }

  // ---------------------------------------------------------------------------
  // Composite-key INNER HASH JOIN tests
  // ---------------------------------------------------------------------------

  @Test
  void shouldReturnMatchingRowsForCompositeKeys() {
    var left =
        rows(
            RelationalRow.of(1, "NORTH", "Alice"),
            RelationalRow.of(2, "SOUTH", "Bob"),
            RelationalRow.of(3, "EAST", "Charlie"));

    var right =
        rows(
            RelationalRow.of(1, "NORTH", "Order-A"),
            RelationalRow.of(2, "SOUTH", "Order-B"),
            RelationalRow.of(1, "SOUTH", "Order-C"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(2, result.size());
    assertEquals("Alice", result.get(0).getValue(2));
    assertEquals("Order-A", result.get(0).getValue(5));
    assertEquals("Bob", result.get(1).getValue(2));
    assertEquals("Order-B", result.get(1).getValue(5));
  }

  @Test
  void shouldNotMatchWhenOnlyOneCompositeKeyComponentMatches() {
    var left = rows(RelationalRow.of(1, "NORTH", "Alice"));

    var right =
        rows(RelationalRow.of(1, "SOUTH", "Order-A"), RelationalRow.of(2, "NORTH", "Order-B"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(List.of(), result);
  }

  @Test
  void shouldReturnMultipleMatchesForDuplicateCompositeKeys() {
    var left = rows(RelationalRow.of(1, "NORTH", "Alice"));

    var right =
        rows(
            RelationalRow.of(1, "NORTH", "Order-A"),
            RelationalRow.of(1, "NORTH", "Order-B"),
            RelationalRow.of(1, "SOUTH", "Order-C"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(2, result.size());
    assertEquals("Order-A", result.get(0).getValue(5));
    assertEquals("Order-B", result.get(1).getValue(5));
  }

  @Test
  void shouldNotMatchWhenFirstCompositeKeyComponentIsNull() {
    var left = rows(RelationalRow.of(null, "NORTH", "Alice"));
    var right = rows(RelationalRow.of(null, "NORTH", "Order-A"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(List.of(), result);
  }

  @Test
  void shouldNotMatchWhenSecondCompositeKeyComponentIsNull() {
    var left = rows(RelationalRow.of(1, null, "Alice"));
    var right = rows(RelationalRow.of(1, null, "Order-A"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(List.of(), result);
  }

  @Test
  void shouldNormalizeNumericValuesInCompositeKeys() {
    var left = rows(RelationalRow.of(10, new BigDecimal("20.0"), "Alice"));
    var right = rows(RelationalRow.of(new BigDecimal("10.0"), 20, "Order-A"));

    List<RelationalRow> result =
        execute(
            left,
            right,
            List.of(row -> row.getValue(0), row -> row.getValue(1)),
            List.of(row -> row.getValue(0), row -> row.getValue(1)));

    assertEquals(1, result.size());
    assertEquals("Alice", result.get(0).getValue(2));
    assertEquals("Order-A", result.get(0).getValue(5));
  }

  @Test
  void shouldRejectMismatchedCompositeKeyExtractorCounts() {
    PhysicalOperator left = rows(RelationalRow.of(1, "NORTH"));
    PhysicalOperator right = rows(RelationalRow.of(1, "NORTH"));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new HashJoinOperator(
                left,
                right,
                List.of(row -> row.getValue(0), row -> row.getValue(1)),
                List.of(row -> row.getValue(0))));
  }

  // ---------------------------------------------------------------------------
  // Streaming execution tests
  // ---------------------------------------------------------------------------

  @Test
  void shouldNotConsumeProbeRowsDuringOpen() {
    TrackingOperator left = new TrackingOperator(List.of(RelationalRow.of(1, "Alice")));

    TrackingOperator right = new TrackingOperator(List.of(RelationalRow.of(1, "Order-A")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    try {
      RowIterator iterator = operator.open();

      // The build side is consumed during open.
      assertEquals(1, right.rowsRead);

      // The probe side must not be consumed during open.
      assertEquals(0, left.rowsRead);

      iterator.close();
    } finally {
      operator.close();
    }
  }

  @Test
  void shouldConsumeProbeRowsIncrementallyAndPreserveDuplicateMatches() {
    TrackingOperator left =
        new TrackingOperator(List.of(RelationalRow.of(1, "Alice"), RelationalRow.of(2, "Bob")));

    TrackingOperator right =
        new TrackingOperator(
            List.of(
                RelationalRow.of(1, "Order-A"),
                RelationalRow.of(1, "Order-B"),
                RelationalRow.of(2, "Order-C")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    try {
      RowIterator iterator = operator.open();

      assertEquals(0, left.rowsRead);

      assertTrue(iterator.hasNext());
      assertEquals(1, left.rowsRead);

      assertEquals(RelationalRow.of(1, "Alice", 1, "Order-A"), iterator.next());

      // The second duplicate match must be returned without reading another probe row.
      assertTrue(iterator.hasNext());
      assertEquals(1, left.rowsRead);

      assertEquals(RelationalRow.of(1, "Alice", 1, "Order-B"), iterator.next());

      // Only after consuming both matches should the next probe row be read.
      assertTrue(iterator.hasNext());
      assertEquals(2, left.rowsRead);

      assertEquals(RelationalRow.of(2, "Bob", 2, "Order-C"), iterator.next());

      assertFalse(iterator.hasNext());

      assertEquals(1, left.iteratorCloseCount);
      assertEquals(1, left.operatorCloseCount);
      assertEquals(1, right.operatorCloseCount);
    } finally {
      operator.close();
    }
  }

  @Test
  void shouldCloseProbeResourcesWhenIteratorIsClosedEarly() {
    TrackingOperator left =
        new TrackingOperator(List.of(RelationalRow.of(1, "Alice"), RelationalRow.of(2, "Bob")));

    TrackingOperator right =
        new TrackingOperator(
            List.of(RelationalRow.of(1, "Order-A"), RelationalRow.of(2, "Order-B")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    RowIterator iterator = operator.open();

    assertTrue(iterator.hasNext());
    assertEquals(1, left.rowsRead);

    // Simulate a consumer that stops before reading the complete result.
    iterator.close();

    assertEquals(1, left.iteratorCloseCount);
    assertEquals(1, left.operatorCloseCount);
    assertEquals(1, right.operatorCloseCount);

    // Closing again must remain safe.
    iterator.close();
    operator.close();

    assertEquals(1, left.iteratorCloseCount);
    assertEquals(1, left.operatorCloseCount);
    assertEquals(1, right.operatorCloseCount);
  }

  @Test
  void shouldCloseResourcesWhenProbeInputIsExhausted() {
    TrackingOperator left =
        new TrackingOperator(List.of(RelationalRow.of(1, "Alice"), RelationalRow.of(2, "Bob")));

    TrackingOperator right =
        new TrackingOperator(
            List.of(RelationalRow.of(1, "Order-A"), RelationalRow.of(2, "Order-B")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    RowIterator iterator = operator.open();

    List<RelationalRow> result = new ArrayList<>();

    while (iterator.hasNext()) {
      result.add(iterator.next());
    }

    assertEquals(
        List.of(
            RelationalRow.of(1, "Alice", 1, "Order-A"), RelationalRow.of(2, "Bob", 2, "Order-B")),
        result);

    assertEquals(1, left.iteratorCloseCount);
    assertEquals(1, left.operatorCloseCount);
    assertEquals(1, right.operatorCloseCount);

    operator.close();

    assertEquals(1, left.operatorCloseCount);
    assertEquals(1, right.operatorCloseCount);
  }

  @Test
  void shouldCloseResourcesOnlyOnceWhenOperatorAndIteratorAreClosedRepeatedly() {
    TrackingOperator left = new TrackingOperator(List.of(RelationalRow.of(1, "Alice")));

    TrackingOperator right = new TrackingOperator(List.of(RelationalRow.of(1, "Order-A")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    RowIterator iterator = operator.open();

    iterator.close();
    iterator.close();

    operator.close();
    operator.close();

    assertEquals(1, left.iteratorCloseCount);
    assertEquals(1, left.operatorCloseCount);
    assertEquals(1, right.operatorCloseCount);
    assertEquals(1, right.iteratorCloseCount);
  }

  @Test
  void shouldExposeAccurateMetricsAfterCompleteExecution() {
    TrackingOperator left =
        new TrackingOperator(
            List.of(
                RelationalRow.of(1, "Alice"),
                RelationalRow.of(2, "Bob"),
                RelationalRow.of(3, "Charlie")));

    TrackingOperator right =
        new TrackingOperator(
            List.of(
                RelationalRow.of(1, "Order-A"),
                RelationalRow.of(2, "Order-B"),
                RelationalRow.of(null, "Order-C")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    try {
      RowIterator iterator = operator.open();

      List<RelationalRow> result = new ArrayList<>();

      while (iterator.hasNext()) {
        result.add(iterator.next());
      }

      assertEquals(2, result.size());

      assertEquals(new HashJoinMetrics(3, 2, 2, 3, 2, 2, true), operator.metrics());
    } finally {
      operator.close();
    }
  }

  @Test
  void shouldPreservePartialMetricsWhenExecutionIsClosedEarly() {
    TrackingOperator left =
        new TrackingOperator(
            List.of(
                RelationalRow.of(1, "Alice"),
                RelationalRow.of(2, "Bob"),
                RelationalRow.of(3, "Charlie")));

    TrackingOperator right =
        new TrackingOperator(
            List.of(RelationalRow.of(1, "Order-A"), RelationalRow.of(2, "Order-B")));

    HashJoinOperator operator =
        new HashJoinOperator(left, right, row -> row.getValue(0), row -> row.getValue(0));

    RowIterator iterator = operator.open();

    try {
      assertTrue(iterator.hasNext());

      assertEquals(RelationalRow.of(1, "Alice", 1, "Order-A"), iterator.next());

      iterator.close();

      assertEquals(new HashJoinMetrics(2, 2, 2, 1, 1, 1, false), operator.metrics());

      assertEquals(1, left.iteratorCloseCount);
      assertEquals(1, left.operatorCloseCount);
      assertEquals(1, right.operatorCloseCount);
    } finally {
      operator.close();
    }
  }

  // ---------------------------------------------------------------------------
  // Execution helpers
  // ---------------------------------------------------------------------------

  private List<RelationalRow> execute(PhysicalOperator left, PhysicalOperator right) {
    return execute(left, right, List.of(row -> row.getValue(0)), List.of(row -> row.getValue(0)));
  }

  private List<RelationalRow> execute(
      PhysicalOperator left,
      PhysicalOperator right,
      List<Function<RelationalRow, Object>> leftKeyExtractors,
      List<Function<RelationalRow, Object>> rightKeyExtractors) {

    HashJoinOperator operator =
        new HashJoinOperator(left, right, leftKeyExtractors, rightKeyExtractors);

    List<RelationalRow> result = new ArrayList<>();

    try {
      RowIterator iterator = operator.open();

      while (iterator.hasNext()) {
        result.add(iterator.next());
      }

      iterator.close();
    } finally {
      operator.close();
    }

    return result;
  }

  private PhysicalOperator rows(RelationalRow... rows) {
    return new InMemoryOperator(List.of(rows));
  }

  // ---------------------------------------------------------------------------
  // In-memory physical operator used by tests
  // ---------------------------------------------------------------------------

  private static final class InMemoryOperator implements PhysicalOperator {

    private final List<RelationalRow> rows;
    private boolean opened;
    private boolean closed;

    private InMemoryOperator(List<RelationalRow> rows) {
      this.rows = rows;
    }

    @Override
    public RowIterator open() {
      if (closed || opened) {
        throw new IllegalStateException("Operator cannot be opened");
      }

      opened = true;
      Iterator<RelationalRow> iterator = rows.iterator();

      return new RowIterator() {

        private boolean iteratorClosed;

        @Override
        public boolean hasNext() {
          return !iteratorClosed && iterator.hasNext();
        }

        @Override
        public RelationalRow next() {
          if (iteratorClosed || !iterator.hasNext()) {
            throw new java.util.NoSuchElementException();
          }

          return iterator.next();
        }

        @Override
        public void close() {
          iteratorClosed = true;
        }
      };
    }

    @Override
    public void close() {
      closed = true;
    }
  }

  // ---------------------------------------------------------------------------
  // Tracking operator used to verify streaming and resource lifecycle
  // ---------------------------------------------------------------------------

  private static final class TrackingOperator implements PhysicalOperator {

    private final List<RelationalRow> rows;

    private int rowsRead;
    private int iteratorCloseCount;
    private int operatorCloseCount;

    private boolean opened;
    private boolean closed;

    private TrackingOperator(List<RelationalRow> rows) {
      this.rows = rows;
    }

    @Override
    public RowIterator open() {
      if (closed || opened) {
        throw new IllegalStateException("Operator cannot be opened");
      }

      opened = true;
      Iterator<RelationalRow> delegate = rows.iterator();

      return new RowIterator() {

        private boolean iteratorClosed;

        @Override
        public boolean hasNext() {
          return !iteratorClosed && delegate.hasNext();
        }

        @Override
        public RelationalRow next() {
          if (iteratorClosed || !delegate.hasNext()) {
            throw new java.util.NoSuchElementException();
          }

          rowsRead++;

          return delegate.next();
        }

        @Override
        public void close() {
          if (!iteratorClosed) {
            iteratorClosed = true;
            iteratorCloseCount++;
          }
        }
      };
    }

    @Override
    public void close() {
      if (!closed) {
        closed = true;
        operatorCloseCount++;
      }
    }
  }
}
