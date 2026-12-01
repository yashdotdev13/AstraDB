package io.astradb.queryexecutor.operator.join;

import io.astradb.queryexecutor.operator.PhysicalOperator;
import io.astradb.queryexecutor.operator.RowIterator;
import io.astradb.sql.model.RelationalRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.Function;

/**
 * Physical operator that executes an INNER equi-join using a hash-based algorithm.
 *
 * <p>The right input is used to build a hash table. The left input is then used to probe the hash
 * table. Matching rows are emitted with left-side values followed by right-side values.
 *
 * <p>Supports single-column and composite join keys. NULL join keys do not match, following SQL
 * equality semantics.
 *
 * <p>The build side is materialized into a hash table, while the probe side and join results are
 * processed incrementally.
 */
public final class HashJoinOperator implements PhysicalOperator {

  private final PhysicalOperator leftInput;
  private final PhysicalOperator rightInput;
  private final List<Function<RelationalRow, Object>> leftKeyExtractors;
  private final List<Function<RelationalRow, Object>> rightKeyExtractors;

  private HashJoinRowIterator activeIterator;
  private boolean opened;
  private boolean closed;

  private long buildRowsRead;
  private long buildRowsIndexed;
  private long distinctBuildKeys;
  private long probeRowsRead;
  private long probeRowsWithMatches;
  private long outputRows;
  private boolean completed;

  /**
   * Creates a single-column INNER HASH JOIN operator.
   *
   * @param leftInput left input operator
   * @param rightInput right input operator
   * @param leftKeyExtractor extracts the join key from a left row
   * @param rightKeyExtractor extracts the join key from a right row
   */
  public HashJoinOperator(
      PhysicalOperator leftInput,
      PhysicalOperator rightInput,
      Function<RelationalRow, Object> leftKeyExtractor,
      Function<RelationalRow, Object> rightKeyExtractor) {

    this(
        leftInput,
        rightInput,
        List.of(Objects.requireNonNull(leftKeyExtractor, "Left key extractor must not be null")),
        List.of(Objects.requireNonNull(rightKeyExtractor, "Right key extractor must not be null")));
  }

  /**
   * Creates a single-column or composite-key INNER HASH JOIN operator.
   *
   * @param leftInput left input operator
   * @param rightInput right input operator
   * @param leftKeyExtractors extractors for left-side join key components
   * @param rightKeyExtractors extractors for right-side join key components
   */
  public HashJoinOperator(
      PhysicalOperator leftInput,
      PhysicalOperator rightInput,
      List<Function<RelationalRow, Object>> leftKeyExtractors,
      List<Function<RelationalRow, Object>> rightKeyExtractors) {

    this.leftInput = Objects.requireNonNull(leftInput, "Left input must not be null");
    this.rightInput = Objects.requireNonNull(rightInput, "Right input must not be null");

    this.leftKeyExtractors =
        List.copyOf(
            Objects.requireNonNull(leftKeyExtractors, "Left key extractors must not be null"));

    this.rightKeyExtractors =
        List.copyOf(
            Objects.requireNonNull(rightKeyExtractors, "Right key extractors must not be null"));

    if (this.leftKeyExtractors.isEmpty()
        || this.leftKeyExtractors.size() != this.rightKeyExtractors.size()) {
      throw new IllegalArgumentException("Join key extractors must have matching non-zero sizes");
    }
  }

  /**
   * Returns an immutable snapshot of the metrics collected so far.
   *
   * @return current execution metrics
   */
  public HashJoinMetrics metrics() {
    return new HashJoinMetrics(
        buildRowsRead,
        buildRowsIndexed,
        distinctBuildKeys,
        probeRowsRead,
        probeRowsWithMatches,
        outputRows,
        completed);
  }

  @Override
  public RowIterator open() {
    if (closed) {
      throw new IllegalStateException("Hash join operator is already closed");
    }

    if (opened) {
      throw new IllegalStateException("Hash join operator has already been opened");
    }

    opened = true;

    try {
      Map<List<Object>, List<RelationalRow>> hashTable = buildHashTable();

      RowIterator probeIterator = leftInput.open();

      activeIterator = new HashJoinRowIterator(hashTable, probeIterator);

      return activeIterator;
    } catch (RuntimeException exception) {
      try {
        close();
      } catch (RuntimeException closeException) {
        exception.addSuppressed(closeException);
      }

      throw exception;
    }
  }

  /**
   * Builds the hash table directly from the right-side iterator.
   *
   * <p>Duplicate keys retain their original input order. Rows with NULL join-key components are
   * excluded according to SQL equality semantics.
   *
   * @return hash table containing right-side rows
   */
  private Map<List<Object>, List<RelationalRow>> buildHashTable() {
    Map<List<Object>, List<RelationalRow>> hashTable = new HashMap<>();

    try (RowIterator iterator = rightInput.open()) {
      while (iterator.hasNext()) {
        RelationalRow rightRow = iterator.next();
        buildRowsRead++;

        List<Object> key = extractKey(rightRow, rightKeyExtractors);

        if (key == null) {
          continue;
        }

        hashTable.computeIfAbsent(key, ignored -> new ArrayList<>()).add(rightRow);
        buildRowsIndexed++;
      }
    }

    distinctBuildKeys = hashTable.size();

    return hashTable;
  }

  private List<Object> extractKey(
      RelationalRow row, List<Function<RelationalRow, Object>> extractors) {

    List<Object> key = new ArrayList<>(extractors.size());

    for (Function<RelationalRow, Object> extractor : extractors) {
      Object value = normalizeKey(extractor.apply(row));

      if (value == null) {
        return null;
      }

      key.add(value);
    }

    return List.copyOf(key);
  }

  /** Normalizes numeric values so numerically equivalent values produce equivalent hash keys. */
  private Object normalizeKey(Object key) {
    if (key instanceof Number number) {
      return new BigDecimal(number.toString()).stripTrailingZeros();
    }

    return key;
  }

  /**
   * Combines a matching left row and right row.
   *
   * <p>Left-side values are placed before right-side values.
   */
  private RelationalRow combine(RelationalRow leftRow, RelationalRow rightRow) {
    List<Object> values = new ArrayList<>(leftRow.size() + rightRow.size());
    values.addAll(leftRow.values());
    values.addAll(rightRow.values());

    return new RelationalRow(values);
  }

  @Override
  public void close() {
    if (closed) {
      return;
    }

    closed = true;

    RuntimeException failure = null;

    if (activeIterator != null) {
      try {
        activeIterator.closeFromOperator();
      } catch (RuntimeException exception) {
        failure = exception;
      }
    }

    try {
      leftInput.close();
    } catch (RuntimeException exception) {
      if (failure == null) {
        failure = exception;
      } else {
        failure.addSuppressed(exception);
      }
    }

    try {
      rightInput.close();
    } catch (RuntimeException exception) {
      if (failure == null) {
        failure = exception;
      } else {
        failure.addSuppressed(exception);
      }
    }

    if (failure != null) {
      throw failure;
    }
  }

  /**
   * Iterator that incrementally probes the hash table and produces joined rows.
   *
   * <p>It retains only the current probe row, its matching build-side rows, and the next output
   * row. It does not materialize the complete probe input or join result.
   */
  private final class HashJoinRowIterator implements RowIterator {

    private final Map<List<Object>, List<RelationalRow>> hashTable;
    private final RowIterator probeIterator;

    private RelationalRow currentProbeRow;
    private List<RelationalRow> currentMatches;
    private int matchIndex;

    private RelationalRow nextRow;
    private boolean nextRowReady;
    private boolean iteratorClosed;

    private HashJoinRowIterator(
        Map<List<Object>, List<RelationalRow>> hashTable, RowIterator probeIterator) {
      this.hashTable = hashTable;
      this.probeIterator = probeIterator;
    }

    @Override
    public boolean hasNext() {
      if (iteratorClosed) {
        return false;
      }

      if (nextRowReady) {
        return true;
      }

      try {
        while (true) {
          // Emit remaining matches for the current probe row.
          if (currentMatches != null && matchIndex < currentMatches.size()) {
            RelationalRow rightRow = currentMatches.get(matchIndex++);
            nextRow = combine(currentProbeRow, rightRow);
            nextRowReady = true;

            return true;
          }

          currentProbeRow = null;
          currentMatches = null;
          matchIndex = 0;

          // No more probe rows means the join is complete.
          if (!probeIterator.hasNext()) {
            completed = true;
            HashJoinOperator.this.close();
            return false;
          }

          // Read exactly one probe row at a time.
          currentProbeRow = probeIterator.next();
          probeRowsRead++;

          List<Object> key = extractKey(currentProbeRow, leftKeyExtractors);

          // NULL join keys cannot match under SQL equality semantics.
          if (key == null) {
            continue;
          }

          currentMatches = hashTable.get(key);

          if (currentMatches == null || currentMatches.isEmpty()) {
            continue;
          }

          probeRowsWithMatches++;
        }
      } catch (RuntimeException exception) {
        try {
          HashJoinOperator.this.close();
        } catch (RuntimeException closeException) {
          exception.addSuppressed(closeException);
        }

        throw exception;
      }
    }

    @Override
    public RelationalRow next() {
      if (!hasNext()) {
        throw new NoSuchElementException("No more rows available");
      }

      RelationalRow result = nextRow;

      nextRow = null;
      nextRowReady = false;
      outputRows++;

      return result;
    }

    @Override
    public void close() {
      HashJoinOperator.this.close();
    }

    /** Releases iterator-owned resources without recursively closing the parent operator. */
    private void closeFromOperator() {
      if (iteratorClosed) {
        return;
      }

      iteratorClosed = true;
      nextRow = null;
      nextRowReady = false;
      currentProbeRow = null;
      currentMatches = null;

      hashTable.clear();

      probeIterator.close();
    }
  }
}
