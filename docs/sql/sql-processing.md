# SQL Processing

This document describes how AstraDB currently processes SQL statements,
from SQL text through parsing, validation, logical planning, and
execution.

It is an implementation-oriented overview. Detailed logical-plan rules
belong in [Logical Planning](logical-planning.md), while operator
translation and runtime behavior belong in [Physical
Execution](physical-execution.md).

## 1. High-level pipeline

AstraDB uses Apache Calcite for SQL parsing, schema-aware validation,
and relational representation. The `astra-sql` module owns SQL-facing
models and planning. The `astra-query-executor` module translates
supported plans into AstraDB physical operators and executes them
against transaction-backed relational table access.

``` mermaid
flowchart TD
    A["SQL statement + SqlSchema"] --> B["SqlPlanner"]
    B --> C["Calcite parse"]
    C --> D["Calcite validation"]
    D --> E["SqlStatementClassifier"]
    E --> F["SqlPlan"]
    F --> G{"Statement type"}
    G -->|SELECT| H["PhysicalPlanTranslator"]
    H --> I["PhysicalOperator tree"]
    I --> J["PhysicalPlanExecutor"]
    G -->|INSERT / UPDATE / DELETE / MERGE| K["DmlExecutor"]
    K --> L["DML-specific executor"]
    J --> M["SqlExecutionResult"]
    L --> M
```

The diagram shows the responsibilities of the SQL execution path. It
does not imply that every SQL construct accepted by Calcite is supported
by AstraDB's physical executor.

## 2. Main modules and responsibilities

  -----------------------------------------------------------------------
Component                           Responsibility
  ----------------------------------- -----------------------------------
`astra-sql`                         SQL parsing, schema adaptation,
validation, statement
classification, logical plans,
optimization contracts and SQL
models

`astra-query-executor`              SQL execution coordination,
logical-to-physical translation,
physical operators, DML execution
and relational table access

`astra-transaction`                 Transaction lifecycle used by SQL
execution

`astra-storage`                     Persistent MVCC/WAL-backed storage
used through transaction-backed
access
  -----------------------------------------------------------------------

`astra-query-coordinator` also contains a generic coordinator for
key-value `ExecutionRequest` operations. That class is a separate path
from the SQL-specific `SqlExecutionCoordinator`; do not treat the two as
one SQL pipeline.

## 3. SQL input and schema metadata

The SQL execution entry point is:

``` java
SqlExecutionCoordinator.execute(
    String sql,
    SqlSchema schema,
    Transaction<String, RelationalRow> transaction)
```

The caller supplies three things:

-   SQL text.
-   An `SqlSchema` describing the tables and columns available to the
    statement.
-   An already active transaction.

The coordinator does not begin, commit, or roll back the transaction.
Transaction lifecycle remains the caller's responsibility.

`SqlSchema` is adapted to Calcite's schema model by
`CalciteSchemaAdapter`. The adapter exposes AstraDB tables as Calcite
tables and maps column metadata to Calcite SQL types and nullability.
Table and column identifiers are normalized to uppercase when building
the Calcite schema.

This metadata is important: validation is performed against the supplied
schema, not against an automatically discovered global catalog in this
path.

## 4. Parsing

`AstraSqlParser` wraps Calcite's SQL parser:

``` java
SqlNode parsed = new AstraSqlParser().parse(sql);
```

The parser returns a Calcite `SqlNode`, which represents the parsed SQL
syntax tree.

The parser rejects null input and blank input. Calcite syntax errors are
wrapped in AstraDB's `SqlParseException`.

`SqlPlanner` also performs parsing as part of its complete planning
workflow. The standalone parser class is useful when the caller only
needs a parsed syntax tree.

## 5. Validation

`AstraSqlValidator` and `SqlPlanner` create a Calcite planner configured
with the schema adapter.

Validation checks whether the statement is semantically consistent with
the supplied schema. Examples include references to unknown tables and
unknown columns.

Validation failures are exposed as `SqlValidationException`; syntax
failures are exposed as `SqlParseException`.

The schema adapter maps each `SqlColumn` to a Calcite `RelDataType`,
including its declared SQL type and nullable flag. The supported type
names therefore need to be compatible with Calcite's `SqlTypeName` enum.

## 6. Statement classification and `SqlPlan`

`SqlStatementClassifier` maps Calcite `SqlKind` values to AstraDB
statement types:

Calcite kind   AstraDB type
  -------------- --------------
`SELECT`       `SELECT`
`INSERT`       `INSERT`
`UPDATE`       `UPDATE`
`DELETE`       `DELETE`
`MERGE`        `MERGE`
Other kinds    `OTHER`

After parsing and validation, `SqlPlanner` creates a `SqlPlan`
containing:

-   Original SQL text.
-   Classified `SqlStatementType`.
-   Validated Calcite `SqlNode`.
-   An optional Calcite logical `RelNode`.

The logical plan is optional because relational conversion is not
performed for every statement type. In the current implementation,
`SELECT`, `UPDATE`, `DELETE`, and `MERGE` are converted with
`planner.rel(...)`. `INSERT` is classified and validated but has no
logical relational plan; its executor reads the validated `SqlInsert`
syntax node directly.

## 7. Logical optimization

`SqlOptimizer` accepts a `SqlPlan` that contains a logical relational
plan. It builds an Apache Calcite `HepProgram` and runs it using
`HepPlanner`.

The current configurable rules include:

-   Filter/project transpose.
-   Project merge.
-   Filter merge.
-   Constant-expression reduction in filters and projects.

The optimizer returns a `SqlOptimizationResult` containing both the
original and optimized `RelNode`.

The SQL execution coordinator's current SELECT path calls
`SqlPlanner.plan(...)` and passes the resulting plan to
`PhysicalPlanTranslator`. It does not explicitly invoke `SqlOptimizer`
in that method. Treat the optimizer as an available planning component,
not as proof that every SQL execution automatically runs those rewrite
rules.

Cost-based join strategy selection is implemented in the query-executor
translation path and is described in the query optimization and physical
execution documentation.

## 8. Execution dispatch

`SqlExecutionCoordinator` plans the SQL and dispatches based on
`SqlStatementType`.

### SELECT

1.  Construct a `PhysicalPlanTranslator` with table access, the active
    transaction, schema, and optional statistics provider.
2.  Translate the Calcite logical plan into a tree of AstraDB
    `PhysicalOperator` instances.
3.  Pass the physical operator tree to `PhysicalPlanExecutor`.
4.  Wrap the returned rows in `SqlExecutionResult`.

The translator currently handles relational nodes including table scans,
joins, aggregates, filters, projects, and sorts. A relational node
without a translator implementation fails with
`UnsupportedOperationException`.

### INSERT

`DmlExecutor` delegates to `InsertExecutor`. The current implementation
supports `INSERT ... VALUES` with literal values and supported `CAST`
wrappers. It resolves target columns, converts values to the declared
column types, checks nullability, builds all rows, and only then stages
writes through transaction-backed table access.

`INSERT ... SELECT` is not supported by this implementation.

### UPDATE

`UpdateExecutor` consumes the Calcite `TableModify` logical plan. It
currently expects the supported shape of a project over either a table
scan or a filter over a table scan. It scans rows in the transaction,
evaluates the optional filter, evaluates replacement expressions,
validates the replacement rows, and stages updates.

### DELETE

`DeleteExecutor` also consumes a `TableModify` plan and expects a
project over a table scan or a filter over a table scan. It first
identifies matching row keys, then stages their deletion in the
transaction.

### MERGE

The classifier and planner recognize `MERGE`, and Calcite can produce a
`TableModify` plan for it. `DmlExecutor` also has a `MergeExecutor`
delegation. This should not be read as blanket support for every SQL
MERGE form: supported source/target shapes and clauses are constrained
by the current executor implementation and tests.

### Other statement types

Statements classified as `OTHER` are rejected by
`SqlExecutionCoordinator` with `QueryExecutionException`.

## 9. Transaction boundary

SQL execution receives an existing transaction. DML executors stage
mutations through `TransactionBackedRelationalTableAccess`; they do not
commit the transaction themselves.

This enables multiple statements to participate in one transaction. For
example, an INSERT can be followed by a SELECT in the same transaction
and the SELECT can observe the staged write. The caller later decides
whether to commit or roll back.

The SQL coordinator therefore coordinates statement execution, not the
complete transaction lifecycle.

## 10. Error boundaries

The main error categories are:

  -----------------------------------------------------------------------
Stage                               Error type
  ----------------------------------- -----------------------------------
SQL syntax parsing                  `SqlParseException`

Schema/semantic validation          `SqlValidationException`

Logical planning or optimization    `SqlPlanningException`

Physical translation or execution   `QueryExecutionException` or an
unsupported-operation error,
depending on the failure

Transaction lifecycle               Managed by the transaction layer
and caller
  -----------------------------------------------------------------------

The exact exception can depend on whether a failure occurs inside
Calcite, the SQL coordinator, a physical operator, or a DML executor.

## 11. Current implementation boundaries

Keep these limitations in mind when describing SQL support:

-   Calcite parsing or validation success does not guarantee that
    AstraDB can execute the statement.
-   The supplied `SqlSchema` is the schema source used by this planning
    path.
-   `INSERT` currently has no logical `RelNode`; the DML executor works
    from the validated syntax node.
-   SELECT physical translation supports a defined set of Calcite
    relational node types, not every Calcite operator.
-   UPDATE and DELETE executors expect specific relational-plan shapes.
-   SQL execution uses a transaction supplied by the caller; it does not
    automatically commit or roll back.
-   The presence of a statement classifier or Calcite logical plan does
    not by itself establish complete execution support for that SQL
    feature.

## 12. Source code map

Useful implementation files:

``` text
astra-sql/
└── src/main/java/io/astradb/sql/
    ├── parser/
    │   ├── AstraSqlParser.java
    │   └── SqlStatementClassifier.java
    ├── validation/
    │   ├── AstraSqlValidator.java
    │   └── CalciteSchemaAdapter.java
    ├── planning/
    │   ├── SqlPlanner.java
    │   └── SqlOptimizer.java
    └── model/
        ├── SqlPlan.java
        ├── SqlSchema.java
        └── SqlStatementType.java

astra-query-executor/
└── src/main/java/io/astradb/queryexecutor/
    ├── execution/
    │   └── SqlExecutionCoordinator.java
    ├── plan/
    │   └── PhysicalPlanTranslator.java
    └── dml/
        ├── DmlExecutor.java
        ├── InsertExecutor.java
        ├── UpdateExecutor.java
        ├── DeleteExecutor.java
        └── MergeExecutor.java
```

## 13. Related documentation

-   [Logical Planning](logical-planning.md) --- Calcite relational plans
    and logical transformations.
-   [Physical Execution](physical-execution.md) --- translation into
    physical operators and runtime execution.
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
    --- transaction states and caller-managed commit/rollback.
-   [MVCC](../transactions/mvcc.md) --- snapshot visibility and
    versioned storage.
