# Physical Execution

This document describes how AstraDB converts supported Calcite
relational plans into executable physical operators and runs those
operators against transaction-backed relational table access.

Logical planning is covered in [Logical Planning](logical-planning.md).
This page focuses on the physical operator tree, operator behavior, join
selection, row production, and execution boundaries.

## 1. Physical execution pipeline

A SQL `SELECT` follows this path in `SqlExecutionCoordinator`:

``` mermaid
flowchart TD
    A["SQL text + schema + active transaction"] --> B["SqlPlanner.plan"]
    B --> C["Validated SqlPlan / Calcite RelNode"]
    C --> D["PhysicalPlanTranslator"]
    D --> E["PhysicalOperator tree"]
    E --> F["PhysicalPlanExecutor"]
    F --> G["RowIterator"]
    G --> H["Collect rows"]
    H --> I["SqlExecutionResult"]
```

The coordinator supplies the existing transaction to the translator.
Operators use transaction-backed table access so reads respect the
transaction's snapshot and pending mutations.

The current SELECT path does not explicitly invoke `SqlOptimizer` before
physical translation.

## 2. Main physical execution components

  ------------------------------------------------------------------------------
Component                                  Responsibility
  ------------------------------------------ -----------------------------------
`SqlExecutionCoordinator`                  Plans SQL and dispatches supported
statement types

`PhysicalPlanTranslator`                   Converts Calcite relational nodes
into AstraDB physical operators

`PhysicalOperator`                         Defines the lifecycle of an
executable operator

`RowIterator`                              Produces relational rows and
exposes iterator cleanup

`PhysicalPlanExecutor`                     Opens the root operator, collects
rows, and closes resources

`TransactionBackedRelationalTableAccess`   Reads and stages relational rows
through an active transaction

`RexExpressionEvaluator`                   Evaluates Calcite expressions
against AstraDB relational rows
  ------------------------------------------------------------------------------

## 3. Physical operator contract

Every physical operator implements:

``` java
public interface PhysicalOperator extends AutoCloseable {
    RowIterator open();
    void close();
}
```

`open()` creates a `RowIterator` over the operator's output. `close()`
releases resources owned by that operator.

The iterator is also closeable:

``` java
public interface RowIterator
    extends Iterator<RelationalRow>, AutoCloseable {
    void close();
}
```

This contract allows operators to be composed into a tree. A parent
operator opens its child operators and transforms or combines their
rows.

Operators are designed for a single open lifecycle; several
implementations reject attempts to open them more than once or after
closing.

## 4. Translating Calcite nodes

`PhysicalPlanTranslator.translate(RelNode)` dispatches on the Calcite
relational node type.

  -----------------------------------------------------------------------
Calcite node                        AstraDB physical operator
  ----------------------------------- -----------------------------------
`TableScan`                         `TableScanOperator`

`Filter`                            `FilterOperator`

`Project`                           `ExpressionProjectOperator`

`Join`                              `HashJoinOperator` or
`NestedLoopJoinOperator`

`Aggregate`                         `AggregateOperator`

`Sort`                              `SortOperator`, optionally wrapped
by `OffsetOperator` and
`LimitOperator`
  -----------------------------------------------------------------------

Any relational node outside the translator's supported cases throws
`UnsupportedOperationException`.

### Table scan

`TableScanOperator` resolves the table name from the Calcite scan node,
finds the matching `SqlTable` in the supplied `SqlSchema`, and calls:

``` java
tableAccess.scan(transaction, table);
```

`TransactionBackedRelationalTableAccess` scans the transaction's visible
entries and filters them using the table-qualified internal key prefix.
Rows are therefore read through the active transaction rather than by
directly querying RocksDB from the operator.

Important implementation detail: the current table access scan returns a
`List<RelationalRow>`. The table scan iterator iterates over that list;
it is not a storage cursor that lazily fetches one row at a time from
RocksDB.

### Filter

`FilterOperator` evaluates its predicate for input rows and emits only
rows for which the predicate returns `true`.

The translator evaluates the Calcite condition using
`RexExpressionEvaluator`. SQL predicates that evaluate to `null` are not
emitted because the filter accepts only `Boolean.TRUE`.

The filter iterator advances through its input as needed and retains the
next matching row rather than materializing a separate full result list.

### Projection

`ExpressionProjectOperator` evaluates each projection expression for an
input row and constructs a new `RelationalRow` containing the projected
values.

Projection expressions are evaluated through `RexExpressionEvaluator`.
The operator wraps its input iterator and produces projected rows as the
caller requests them.

`ProjectOperator` is also used for selecting a subset of
already-produced columns, including removal of internal sort columns in
the SQL-plan translation path.

### Aggregation

`AggregateOperator` supports the aggregate functions mapped by the
translator:

-   `COUNT(*)`
-   `COUNT(column)`
-   `SUM(column)`
-   `AVG(column)`
-   `MIN(column)`
-   `MAX(column)`

It groups rows by the selected group-key columns and maintains
accumulator state for each group.

The current translator rejects: - Multiple grouping sets. - `DISTINCT`
aggregate calls. - Aggregate `FILTER` clauses. - Aggregate calls with
unsupported function kinds. - Non-`COUNT(*)` aggregate calls that do not
have exactly one input column.

Aggregation consumes its input and builds grouped results before
returning its result iterator. It is therefore a materializing operator,
not a fully streaming group-by implementation.

### Sorting, OFFSET, and LIMIT

`SortOperator` reads all input rows into a list, sorts them using the
configured sort keys, and then exposes the sorted rows through an
iterator.

The translator maps ascending/descending direction and null ordering
from Calcite's `RelFieldCollation`.

For row-count clauses: - `OFFSET` must be a non-negative integer numeric
literal. - `LIMIT`/FETCH must be a non-negative integer numeric
literal. - Expressions or parameterized row counts are rejected by the
current translator. - OFFSET is applied before LIMIT.

When a Calcite `Sort` node has no sort keys but has a row-count clause,
the translator can still apply OFFSET and/or LIMIT without creating a
`SortOperator`.

## 5. Join execution

The translator currently supports `INNER JOIN` and `LEFT JOIN`. Other
join types are rejected.

### Hash Join

For eligible INNER equi-joins, AstraDB can create a `HashJoinOperator`.

The current implementation: 1. Reads the right input and builds a hash
table keyed by the join columns. 2. Opens the left input as the probe
side. 3. Reads one left/probe row at a time. 4. Looks up matching
right/build rows. 5. Emits combined rows incrementally for each match.

The right side is the build side and the left side is the probe side.
The complete build side is retained in the hash table, but the probe
input and full join result are not materialized by the hash join
iterator.

Hash Join supports: - Single-column equi-joins. - Composite equi-join
keys. - Multiple matching rows for duplicate keys. - Equality predicates
combined with `AND`, when each equality compares direct left and right
input references. - Numeric key normalization using `BigDecimal`. - SQL
equality behavior in which NULL join keys do not match.

### Nested Loop Join

`NestedLoopJoinOperator` is used for LEFT JOIN and for INNER JOIN
conditions that cannot use the supported hash-join path.

Its current implementation materializes both input relations, evaluates
the join predicate for each left/right row pair, and materializes the
output rows.

For LEFT JOIN, an unmatched left row is preserved and padded with NULL
values for each right-side column.

This is a straightforward implementation, but its memory and CPU
requirements can grow quickly as input relations become large.

### Join strategy selection and CBO scope

For an INNER equi-join, the translator extracts join-key indexes and
chooses a strategy.

Current behavior: - If no statistics provider is configured, eligible
INNER equi-joins use Hash Join. - Composite-key INNER equi-joins use
Hash Join; the current CBO selection path is limited to one join key. -
If the inputs are not both direct table scans, the translator falls back
to Hash Join for an eligible equi-join. - When the CBO path has
statistics for both direct table scans and a single join key, it
estimates Hash Join and Nested Loop Join costs and delegates the choice
to `JoinStrategySelector`. - Unsupported INNER join predicates use
Nested Loop Join. - LEFT JOIN uses Nested Loop Join.

This is a constrained join-strategy decision, not a general-purpose
optimizer capable of reordering arbitrary join trees or selecting among
all physical algorithms.

The current cost-model defaults and statistics limitations are described
in the query optimization documentation.

## 6. Expression evaluation

`RexExpressionEvaluator` is the bridge between Calcite expression nodes
(`RexNode`) and AstraDB `RelationalRow` values.

The translator uses it for: - Filter predicates. - Projection
expressions. - Join conditions.

The set of supported expression kinds is determined by the evaluator
implementation. A Calcite expression being valid during SQL validation
does not guarantee that AstraDB's evaluator can execute it.

Unsupported expression forms can fail during physical execution.

## 7. Result materialization and resource lifecycle

`PhysicalPlanExecutor.execute(rootOperator)` owns the root operator
lifecycle:

1.  Opens the root operator.
2.  Iterates through all produced rows.
3.  Adds each row to an in-memory list.
4.  Closes the iterator.
5.  Closes the root operator in a `finally` block.
6.  Returns an immutable copy of the collected rows.

The final SELECT result is therefore fully materialized in memory before
`SqlExecutionCoordinator` returns `SqlExecutionResult`.

Some operators produce rows incrementally through iterators, but that
does not make the complete query result streaming to the SQL caller.

### Materialization characteristics

  -----------------------------------------------------------------------
Operator                            Current behavior
  ----------------------------------- -----------------------------------
Table scan                          Reads transaction-visible rows into
a list before iteration

Filter                              Filters input incrementally

Expression projection               Projects rows as they are requested

Hash Join                           Materializes build side; probes and
emits matches incrementally

Nested Loop Join                    Materializes both inputs and the
join output

Aggregate                           Consumes input and materializes
grouped results

Sort                                Materializes all input rows before
sorting

Physical plan executor              Materializes the complete final
result list
  -----------------------------------------------------------------------

This distinction matters when reasoning about memory usage and
scalability.

## 8. SQL execution result

`SqlExecutionCoordinator` returns a `SqlExecutionResult`.

For SELECT, `SqlExecutionResult.query(rows)` contains the query rows and
zero affected rows.

For supported DML operations,
`SqlExecutionResult.modification(statementType, affectedRows)` contains
the statement type and affected-row count, with an empty result-row
list.

The coordinator currently dispatches: - SELECT - INSERT - UPDATE -
DELETE

Although the SQL classifier and planner recognize MERGE, the current
`SqlExecutionCoordinator` switch does not dispatch MERGE to a
`MergeExecutor`; it reaches the unsupported-statement default branch. Do
not describe MERGE as executable through this coordinator without a code
change.

## 9. DML execution and transaction ownership

DML execution is delegated to `DmlExecutor` and its statement-specific
executors.

The DML executors use `TransactionBackedRelationalTableAccess` to stage
inserts, updates, and deletes in the transaction supplied by the caller.

The SQL coordinator does not commit or roll back the transaction. The
caller owns the transaction lifecycle. A successful DML result means the
mutations were staged in that transaction; durable commit is a separate
transaction-layer operation.

## 10. Current execution limitations

When describing the current physical execution engine, keep these
constraints explicit:

-   Only the relational node types handled by `PhysicalPlanTranslator`
    can be executed.
-   Only INNER and LEFT joins are currently supported by the translator.
-   Hash Join is restricted to eligible INNER equi-joins.
-   The CBO join-selection path is limited to one join key and direct
    table-scan inputs with available statistics.
-   Nested Loop Join materializes both inputs and its output.
-   Sort and aggregation are materializing operators.
-   Table scans currently materialize the transaction-visible table rows
    returned by table access.
-   The physical executor materializes the complete final result in
    memory.
-   The SQL caller must provide an active transaction and manage its
    commit/rollback.
-   SQL validation success does not guarantee physical execution
    support.
-   MERGE is recognized during planning but is not dispatched by the
    current SQL execution coordinator.

## 11. Source code map

``` text
astra-query-executor/src/main/java/io/astradb/queryexecutor/
├── execution/
│   └── SqlExecutionCoordinator.java
├── plan/
│   ├── PhysicalPlanTranslator.java
│   ├── PhysicalPlanExecutor.java
│   ├── JoinStrategySelector.java
│   └── RexExpressionEvaluator.java
├── operator/
│   ├── PhysicalOperator.java
│   ├── RowIterator.java
│   ├── TableScanOperator.java
│   ├── filter/
│   │   └── FilterOperator.java
│   ├── project/
│   │   ├── ExpressionProjectOperator.java
│   │   └── ProjectOperator.java
│   ├── join/
│   │   ├── HashJoinOperator.java
│   │   └── NestedLoopJoinOperator.java
│   ├── aggregate/
│   │   └── AggregateOperator.java
│   ├── sort/
│   │   └── SortOperator.java
│   └── limit/
│       ├── OffsetOperator.java
│       └── LimitOperator.java
└── storage/
    └── TransactionBackedRelationalTableAccess.java
```

## 12. Related documentation

-   [SQL Processing](sql-processing.md) --- end-to-end SQL pipeline.
-   [Logical Planning](logical-planning.md) --- Calcite relational plans
    and logical rewrites.
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
    --- caller-managed transaction lifecycle.
-   [MVCC](../transactions/mvcc.md) --- snapshot visibility and
    versioned storage.
-   [Query Optimization](../query-optimization/overview.md) ---
    statistics, cardinality estimation, cost model, and join strategy
    selection.
