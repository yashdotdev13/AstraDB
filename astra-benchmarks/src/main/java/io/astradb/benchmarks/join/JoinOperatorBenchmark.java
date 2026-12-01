package io.astradb.benchmarks.join;

import io.astradb.queryexecutor.operator.PhysicalOperator;
import io.astradb.queryexecutor.operator.RowIterator;
import io.astradb.queryexecutor.operator.join.HashJoinOperator;
import io.astradb.queryexecutor.operator.join.NestedLoopJoinOperator;
import io.astradb.sql.model.RelationalRow;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class JoinOperatorBenchmark {

  private static final int DUPLICATE_FACTOR = 10;

  @Benchmark
  public long hashJoin(HashJoinState state) {
    return consume(state.operator);
  }

  @Benchmark
  public long nestedLoopJoin(NestedLoopState state) {
    return consume(state.operator);
  }

  private static long consume(PhysicalOperator operator) {
    long outputRows = 0;

    try (RowIterator iterator = operator.open()) {
      while (iterator.hasNext()) {
        iterator.next();
        outputRows++;
      }
    } finally {
      operator.close();
    }

    return outputRows;
  }

  private static List<RelationalRow> createRows(int count, Scenario scenario, boolean leftSide) {

    List<RelationalRow> rows = new ArrayList<>(count);

    for (int i = 0; i < count; i++) {
      int key =
          switch (scenario) {
            case ONE_TO_ONE -> i;
            case NO_MATCH -> leftSide ? i : i + count;
            case PARTIAL_MATCH -> leftSide ? i : i + count / 2;
            case DUPLICATES -> i / DUPLICATE_FACTOR;
          };

      rows.add(RelationalRow.of(key, "payload-" + i));
    }

    return List.copyOf(rows);
  }

  private static int expectedOutputRows(int rowCount, Scenario scenario) {
    return switch (scenario) {
      case ONE_TO_ONE -> rowCount;
      case NO_MATCH -> 0;
      case PARTIAL_MATCH -> rowCount / 2;
      case DUPLICATES -> rowCount * DUPLICATE_FACTOR;
    };
  }

  private static void validateOutput(
      PhysicalOperator operator, int expectedRows, String algorithm) {

    long actualRows = consume(operator);

    if (actualRows != expectedRows) {
      throw new IllegalStateException(
          algorithm + " produced " + actualRows + " rows; expected " + expectedRows);
    }
  }

  private enum Scenario {
    ONE_TO_ONE,
    NO_MATCH,
    PARTIAL_MATCH,
    DUPLICATES
  }

  @State(Scope.Thread)
  public static class HashJoinState {

    @Param({"100", "1000", "10000"})
    private int rowCount;

    @Param({"ONE_TO_ONE", "NO_MATCH", "PARTIAL_MATCH", "DUPLICATES"})
    private String scenario;

    private List<RelationalRow> leftRows;
    private List<RelationalRow> rightRows;

    private PhysicalOperator operator;

    @Setup(Level.Trial)
    public void prepareData() {
      Scenario selectedScenario = Scenario.valueOf(scenario);

      leftRows = createRows(rowCount, selectedScenario, true);
      rightRows = createRows(rowCount, selectedScenario, false);

      validateOutput(createOperator(), expectedOutputRows(rowCount, selectedScenario), "Hash Join");
    }

    @Setup(Level.Invocation)
    public void prepareOperator() {
      operator = createOperator();
    }

    private PhysicalOperator createOperator() {
      return new HashJoinOperator(
          new InMemoryOperator(leftRows),
          new InMemoryOperator(rightRows),
          row -> row.getValue(0),
          row -> row.getValue(0));
    }
  }

  @State(Scope.Thread)
  public static class NestedLoopState {

    @Param({"100", "1000", "10000"})
    private int rowCount;

    @Param({"ONE_TO_ONE", "NO_MATCH", "PARTIAL_MATCH", "DUPLICATES"})
    private String scenario;

    private List<RelationalRow> leftRows;
    private List<RelationalRow> rightRows;

    private PhysicalOperator operator;

    @Setup(Level.Trial)
    public void prepareData() {
      Scenario selectedScenario = Scenario.valueOf(scenario);

      leftRows = createRows(rowCount, selectedScenario, true);
      rightRows = createRows(rowCount, selectedScenario, false);

      validateOutput(
          createOperator(), expectedOutputRows(rowCount, selectedScenario), "Nested Loop Join");
    }

    @Setup(Level.Invocation)
    public void prepareOperator() {
      operator = createOperator();
    }

    private PhysicalOperator createOperator() {
      return new NestedLoopJoinOperator(
          new InMemoryOperator(leftRows),
          new InMemoryOperator(rightRows),
          row -> row.getValue(0).equals(row.getValue(2)));
    }
  }

  private static final class InMemoryOperator implements PhysicalOperator {

    private final List<RelationalRow> rows;

    private boolean opened;
    private boolean closed;

    private InMemoryOperator(List<RelationalRow> rows) {
      this.rows = rows;
    }

    @Override
    public RowIterator open() {
      if (closed) {
        throw new IllegalStateException("Operator is closed");
      }

      if (opened) {
        throw new IllegalStateException("Operator has already been opened");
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
          if (iteratorClosed) {
            throw new IllegalStateException("Iterator is closed");
          }

          return delegate.next();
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
}
