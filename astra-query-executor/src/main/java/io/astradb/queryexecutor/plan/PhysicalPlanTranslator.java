package io.astradb.queryexecutor.plan;

import io.astradb.queryexecutor.operator.PhysicalOperator;
import io.astradb.queryexecutor.operator.TableScanOperator;
import io.astradb.queryexecutor.operator.aggregate.AggregateCall;
import io.astradb.queryexecutor.operator.aggregate.AggregateFunction;
import io.astradb.queryexecutor.operator.aggregate.AggregateOperator;
import io.astradb.queryexecutor.operator.filter.FilterOperator;
import io.astradb.queryexecutor.operator.join.HashJoinOperator;
import io.astradb.queryexecutor.operator.join.NestedLoopJoinOperator;
import io.astradb.queryexecutor.operator.limit.LimitOperator;
import io.astradb.queryexecutor.operator.limit.OffsetOperator;
import io.astradb.queryexecutor.operator.project.ExpressionProjectOperator;
import io.astradb.queryexecutor.operator.project.ProjectOperator;
import io.astradb.queryexecutor.operator.sort.SortKey;
import io.astradb.queryexecutor.operator.sort.SortOperator;
import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlPlan;
import io.astradb.sql.model.SqlSchema;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.planning.estimation.CardinalityEstimator;
import io.astradb.sql.planning.estimation.CostEstimate;
import io.astradb.sql.planning.estimation.CostModel;
import io.astradb.sql.planning.estimation.JoinCostEstimator;
import io.astradb.sql.statistics.StatisticsProvider;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.transaction.Transaction;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.apache.calcite.rel.RelFieldCollation;
import org.apache.calcite.rel.RelNode;
import org.apache.calcite.rel.core.*;
import org.apache.calcite.rex.RexCall;
import org.apache.calcite.rex.RexInputRef;
import org.apache.calcite.rex.RexLiteral;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlSelect;

/** Translates Calcite logical relational plans into AstraDB physical operators. */
public final class PhysicalPlanTranslator {

  private final TransactionBackedRelationalTableAccess tableAccess;
  private final Transaction<String, RelationalRow> transaction;
  private final SqlSchema schema;
  private final RexExpressionEvaluator expressionEvaluator;
  private final StatisticsProvider statisticsProvider;
  private final CardinalityEstimator cardinalityEstimator;
  private final JoinCostEstimator joinCostEstimator;
  private final JoinStrategySelector joinStrategySelector;

  public PhysicalPlanTranslator(
      TransactionBackedRelationalTableAccess tableAccess,
      Transaction<String, RelationalRow> transaction,
      SqlSchema schema) {

    this(tableAccess, transaction, schema, null);
  }

  public PhysicalPlanTranslator(
      TransactionBackedRelationalTableAccess tableAccess,
      Transaction<String, RelationalRow> transaction,
      SqlSchema schema,
      StatisticsProvider statisticsProvider) {

    this.tableAccess = Objects.requireNonNull(tableAccess, "Table access must not be null");
    this.transaction = Objects.requireNonNull(transaction, "Transaction must not be null");
    this.schema = Objects.requireNonNull(schema, "Schema must not be null");

    this.statisticsProvider = statisticsProvider;
    this.cardinalityEstimator = new CardinalityEstimator(statisticsProvider);
    this.joinCostEstimator = new JoinCostEstimator();
    this.joinStrategySelector = new JoinStrategySelector(new CostModel());

    this.expressionEvaluator = new RexExpressionEvaluator();
  }

  /**
   * Translates a SQL plan and removes internal columns added for sorting.
   *
   * @param sqlPlan validated SQL plan
   * @return physical operator tree producing only SQL-visible columns
   */
  public PhysicalOperator translate(SqlPlan sqlPlan) {
    Objects.requireNonNull(sqlPlan, "SQL plan must not be null");

    RelNode logicalPlan =
        sqlPlan
            .logicalPlan()
            .orElseThrow(
                () -> new IllegalArgumentException("SQL plan does not contain a logical plan"));

    PhysicalOperator physicalPlan = translate(logicalPlan);

    if (!(logicalPlan instanceof Sort)) {
      return physicalPlan;
    }

    SqlNode validatedStatement = sqlPlan.validatedStatement();

    if (!(validatedStatement instanceof SqlSelect select)) {
      physicalPlan.close();
      throw new UnsupportedOperationException(
          "Only SELECT statements are supported for SQL result projection");
    }

    int visibleColumnCount = select.getSelectList().size();
    int physicalColumnCount = logicalPlan.getRowType().getFieldCount();

    if (visibleColumnCount > physicalColumnCount) {
      physicalPlan.close();
      throw new IllegalStateException(
          "SQL projection contains more columns than the physical plan");
    }

    if (visibleColumnCount == 0) {
      physicalPlan.close();
      throw new UnsupportedOperationException("Empty SQL projections are not supported");
    }

    if (visibleColumnCount == physicalColumnCount) {
      return physicalPlan;
    }

    int[] visibleIndexes = new int[visibleColumnCount];

    for (int i = 0; i < visibleColumnCount; i++) {
      visibleIndexes[i] = i;
    }

    return new ProjectOperator(physicalPlan, visibleIndexes);
  }

  /**
   * Translates a Calcite relational plan into a physical operator tree.
   *
   * @param logicalPlan Calcite logical plan
   * @return physical operator tree
   */
  public PhysicalOperator translate(RelNode logicalPlan) {
    Objects.requireNonNull(logicalPlan, "Logical plan must not be null");

    if (logicalPlan instanceof TableScan tableScan) {
      return translateTableScan(tableScan);
    }

    if (logicalPlan instanceof Join join) {
      return translateJoin(join);
    }

    if (logicalPlan instanceof Aggregate aggregate) {
      return translateAggregate(aggregate);
    }

    if (logicalPlan instanceof Filter filter) {
      return translateFilter(filter);
    }

    if (logicalPlan instanceof Project project) {
      return translateProject(project);
    }

    if (logicalPlan instanceof Sort sort) {
      return translateSort(sort);
    }

    throw new UnsupportedOperationException(
        "Unsupported relational node: " + logicalPlan.getClass().getName());
  }

  private PhysicalOperator translateTableScan(TableScan tableScan) {
    List<String> qualifiedName = tableScan.getTable().getQualifiedName();

    if (qualifiedName.isEmpty()) {
      throw new IllegalArgumentException("Table scan does not contain a qualified table name");
    }

    String tableName = qualifiedName.get(qualifiedName.size() - 1);

    SqlTable table =
        schema
            .findTable(tableName)
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "Table not found in AstraDB schema: " + tableName));

    return new TableScanOperator(tableAccess, transaction, table);
  }

  /**
   * Translates a Calcite aggregate node into a physical aggregation operator.
   *
   * @param aggregate Calcite aggregate node
   * @return physical aggregation operator
   */
  private PhysicalOperator translateAggregate(Aggregate aggregate) {
    if (aggregate.getGroupSets().size() != 1
        || !aggregate.getGroupSets().get(0).equals(aggregate.getGroupSet())) {
      throw new UnsupportedOperationException("Multiple grouping sets are not supported");
    }

    int[] groupByColumns =
        aggregate.getGroupSet().asList().stream().mapToInt(Integer::intValue).toArray();

    List<AggregateCall> aggregateCalls = new ArrayList<>();

    for (org.apache.calcite.rel.core.AggregateCall calciteCall : aggregate.getAggCallList()) {

      if (calciteCall.isDistinct()) {
        throw new UnsupportedOperationException(
            "DISTINCT aggregate functions are not supported yet");
      }

      if (calciteCall.hasFilter()) {
        throw new UnsupportedOperationException("Aggregate FILTER clauses are not supported yet");
      }

      AggregateFunction function =
          switch (calciteCall.getAggregation().getKind()) {
            case COUNT -> AggregateFunction.COUNT;
            case SUM -> AggregateFunction.SUM;
            case AVG -> AggregateFunction.AVG;
            case MIN -> AggregateFunction.MIN;
            case MAX -> AggregateFunction.MAX;
            default ->
                throw new UnsupportedOperationException(
                    "Unsupported aggregate function: " + calciteCall.getAggregation().getName());
          };

      List<Integer> arguments = calciteCall.getArgList();

      if (function == AggregateFunction.COUNT && arguments.isEmpty()) {
        aggregateCalls.add(AggregateCall.countStar());
        continue;
      }

      if (arguments.size() != 1) {
        throw new UnsupportedOperationException(function + " requires exactly one input column");
      }

      int inputColumnIndex = arguments.get(0);

      aggregateCalls.add(
          switch (function) {
            case COUNT -> AggregateCall.count(inputColumnIndex);
            case SUM -> AggregateCall.sum(inputColumnIndex);
            case AVG -> AggregateCall.avg(inputColumnIndex);
            case MIN -> AggregateCall.min(inputColumnIndex);
            case MAX -> AggregateCall.max(inputColumnIndex);
          });
    }

    PhysicalOperator input = translate(aggregate.getInput());

    return new AggregateOperator(input, groupByColumns, aggregateCalls);
  }

  private PhysicalOperator translateFilter(Filter filter) {
    PhysicalOperator input = translate(filter.getInput());
    RexNode condition = filter.getCondition();

    return new FilterOperator(
        input, row -> Boolean.TRUE.equals(expressionEvaluator.evaluate(condition, row)));
  }

  private PhysicalOperator translateProject(Project project) {
    PhysicalOperator input = translate(project.getInput());

    List<Function<RelationalRow, Object>> projections =
        project.getProjects().stream()
            .map(
                expression ->
                    (Function<RelationalRow, Object>)
                        row -> expressionEvaluator.evaluate(expression, row))
            .toList();

    return new ExpressionProjectOperator(input, projections);
  }

  private PhysicalOperator translateSort(Sort sort) {
    // Validate LIMIT and OFFSET before creating child operators.
    Long offset = extractRowCount(sort.offset, "OFFSET");
    Long fetch = extractRowCount(sort.fetch, "LIMIT");

    List<SortKey> sortKeys = new ArrayList<>();

    for (RelFieldCollation fieldCollation : sort.getCollation().getFieldCollations()) {

      SortKey.Direction direction =
          switch (fieldCollation.getDirection()) {
            case ASCENDING, STRICTLY_ASCENDING -> SortKey.Direction.ASCENDING;
            case DESCENDING, STRICTLY_DESCENDING -> SortKey.Direction.DESCENDING;
            default ->
                throw new UnsupportedOperationException(
                    "Unsupported sort direction: " + fieldCollation.getDirection());
          };

      SortKey.NullDirection nullDirection =
          switch (fieldCollation.nullDirection) {
            case FIRST -> SortKey.NullDirection.FIRST;
            case LAST -> SortKey.NullDirection.LAST;
            case UNSPECIFIED ->
                direction == SortKey.Direction.ASCENDING
                    ? SortKey.NullDirection.LAST
                    : SortKey.NullDirection.FIRST;
          };

      sortKeys.add(new SortKey(fieldCollation.getFieldIndex(), direction, nullDirection));
    }

    PhysicalOperator input = translate(sort.getInput());

    // ORDER BY is optional for a SQL LIMIT/OFFSET query.
    if (!sortKeys.isEmpty()) {
      input = new SortOperator(input, sortKeys);
    }

    // Apply OFFSET before LIMIT.
    if (offset != null) {
      input = new OffsetOperator(input, offset);
    }

    if (fetch != null) {
      input = new LimitOperator(input, fetch);
    }

    return input;
  }

  /**
   * Extracts a non-negative numeric literal from a Calcite row-count expression.
   *
   * @param expression Calcite OFFSET or FETCH expression
   * @param clause SQL clause name used in error messages
   * @return extracted value, or null when the clause is absent
   */
  private Long extractRowCount(RexNode expression, String clause) {
    if (expression == null) {
      return null;
    }

    if (!(expression instanceof RexLiteral literal)) {
      throw new UnsupportedOperationException(
          clause + " currently supports only numeric literal values");
    }

    Object value = literal.getValue();

    if (!(value instanceof Number number)) {
      throw new IllegalArgumentException(clause + " must be a numeric literal");
    }

    try {
      long rowCount = new BigDecimal(number.toString()).longValueExact();

      if (rowCount < 0) {
        throw new IllegalArgumentException(clause + " must not be negative");
      }

      return rowCount;
    } catch (NumberFormatException | ArithmeticException exception) {
      throw new IllegalArgumentException(
          clause + " must be a valid non-negative integer", exception);
    }
  }

  /**
   * Translates a Calcite join node into a physical join operator.
   *
   * <p>INNER equi-joins use Hash Join. LEFT JOIN and unsupported INNER JOIN conditions use Nested
   * Loop Join.
   *
   * @param join Calcite join node
   * @return physical join operator
   */
  private PhysicalOperator translateJoin(Join join) {
    JoinRelType joinType = join.getJoinType();

    if (joinType != JoinRelType.INNER && joinType != JoinRelType.LEFT) {
      throw new UnsupportedOperationException(
          "Only INNER JOIN and LEFT JOIN are supported currently: " + joinType);
    }

    PhysicalOperator leftInput = translate(join.getLeft());

    try {
      PhysicalOperator rightInput = translate(join.getRight());

      if (joinType == JoinRelType.INNER) {
        JoinKeyIndexes joinKeys = extractEquiJoinKeys(join);

        if (joinKeys != null) {
          JoinStrategy strategy = selectJoinStrategy(join, joinKeys);

          if (strategy == JoinStrategy.HASH_JOIN) {
            List<Function<RelationalRow, Object>> leftExtractors =
                joinKeys.leftIndexes().stream()
                    .<Function<RelationalRow, Object>>map(index -> row -> row.getValue(index))
                    .toList();

            List<Function<RelationalRow, Object>> rightExtractors =
                joinKeys.rightIndexes().stream()
                    .<Function<RelationalRow, Object>>map(index -> row -> row.getValue(index))
                    .toList();

            return new HashJoinOperator(leftInput, rightInput, leftExtractors, rightExtractors);
          }
        }
      }

      boolean leftOuter = joinType == JoinRelType.LEFT;
      int rightColumnCount = join.getRight().getRowType().getFieldCount();

      return new NestedLoopJoinOperator(
          leftInput,
          rightInput,
          row -> Boolean.TRUE.equals(expressionEvaluator.evaluate(join.getCondition(), row)),
          leftOuter,
          rightColumnCount);

    } catch (RuntimeException exception) {
      leftInput.close();
      throw exception;
    }
  }

  private JoinStrategy selectJoinStrategy(Join join, JoinKeyIndexes joinKeys) {
    // Preserve the existing Hash Join behavior when CBO is unavailable.
    if (statisticsProvider == null || joinKeys.leftIndexes().size() != 1) {
      return JoinStrategy.HASH_JOIN;
    }

    JoinInputStatistics left = findJoinInputStatistics(join.getLeft());
    JoinInputStatistics right = findJoinInputStatistics(join.getRight());

    // CBO currently supports direct table scans only.
    if (left == null || right == null) {
      return JoinStrategy.HASH_JOIN;
    }

    int leftIndex = joinKeys.leftIndexes().get(0);
    int rightIndex = joinKeys.rightIndexes().get(0);

    if (leftIndex >= left.table().columns().size()
        || rightIndex >= right.table().columns().size()) {
      return JoinStrategy.HASH_JOIN;
    }

    String leftColumn = left.table().columns().get(leftIndex).name();
    String rightColumn = right.table().columns().get(rightIndex).name();

    CostEstimate hashJoinEstimate =
        joinCostEstimator.estimateInnerHashJoin(
            left.statistics(), leftColumn, right.statistics(), rightColumn, cardinalityEstimator);

    CostEstimate nestedLoopEstimate =
        joinCostEstimator.estimateInnerNestedLoopJoin(
            left.statistics(), leftColumn, right.statistics(), rightColumn, cardinalityEstimator);

    return joinStrategySelector.select(hashJoinEstimate, nestedLoopEstimate);
  }

  private JoinInputStatistics findJoinInputStatistics(RelNode input) {
    if (!(input instanceof TableScan tableScan)) {
      return null;
    }

    List<String> qualifiedName = tableScan.getTable().getQualifiedName();

    if (qualifiedName.isEmpty()) {
      return null;
    }

    String tableName = qualifiedName.get(qualifiedName.size() - 1);

    SqlTable table = schema.findTable(tableName).orElse(null);

    if (table == null) {
      return null;
    }

    return statisticsProvider
        .getTableStatistics(table.name())
        .map(statistics -> new JoinInputStatistics(table, statistics))
        .orElse(null);
  }

  /**
   * Extracts composite equi-join keys from a Calcite join condition.
   *
   * <p>Supports equality predicates between direct left-side and right-side input references,
   * combined using AND.
   *
   * <p>If any predicate is unsupported, the method returns null so the caller can use Nested Loop
   * Join instead.
   *
   * @param join Calcite join node
   * @return extracted key indexes, or null if the condition is unsupported
   */
  private JoinKeyIndexes extractEquiJoinKeys(Join join) {
    List<Integer> leftIndexes = new ArrayList<>();
    List<Integer> rightIndexes = new ArrayList<>();

    boolean supported =
        collectEquiJoinKeys(
            join.getCondition(),
            join.getLeft().getRowType().getFieldCount(),
            leftIndexes,
            rightIndexes);

    if (!supported || leftIndexes.isEmpty()) {
      return null;
    }

    return new JoinKeyIndexes(List.copyOf(leftIndexes), List.copyOf(rightIndexes));
  }

  /**
   * Recursively extracts equality predicates from an AND expression.
   *
   * @param condition Calcite join condition
   * @param leftColumnCount number of columns in the left input
   * @param leftIndexes extracted left-side column indexes
   * @param rightIndexes extracted right-side column indexes
   * @return true when the complete condition contains only supported equi-join predicates
   */
  private boolean collectEquiJoinKeys(
      RexNode condition,
      int leftColumnCount,
      List<Integer> leftIndexes,
      List<Integer> rightIndexes) {

    if (!(condition instanceof RexCall call)) {
      return false;
    }

    if (call.getKind() == SqlKind.AND) {
      if (call.getOperands().isEmpty()) {
        return false;
      }

      for (RexNode operand : call.getOperands()) {
        if (!collectEquiJoinKeys(operand, leftColumnCount, leftIndexes, rightIndexes)) {
          return false;
        }
      }

      return true;
    }

    if (call.getKind() != SqlKind.EQUALS || call.getOperands().size() != 2) {
      return false;
    }

    RexNode firstOperand = call.getOperands().get(0);
    RexNode secondOperand = call.getOperands().get(1);

    if (!(firstOperand instanceof RexInputRef firstRef)
        || !(secondOperand instanceof RexInputRef secondRef)) {
      return false;
    }

    int firstIndex = firstRef.getIndex();
    int secondIndex = secondRef.getIndex();

    // left.column = right.column
    if (firstIndex < leftColumnCount && secondIndex >= leftColumnCount) {
      leftIndexes.add(firstIndex);
      rightIndexes.add(secondIndex - leftColumnCount);
      return true;
    }

    // right.column = left.column
    if (secondIndex < leftColumnCount && firstIndex >= leftColumnCount) {
      leftIndexes.add(secondIndex);
      rightIndexes.add(firstIndex - leftColumnCount);
      return true;
    }

    return false;
  }

  /** Stores the table metadata and statistics used for join cost estimation. */
  private record JoinInputStatistics(SqlTable table, TableStatistics statistics) {}

  /** Stores corresponding left and right join-key indexes. */
  private record JoinKeyIndexes(List<Integer> leftIndexes, List<Integer> rightIndexes) {}
}
