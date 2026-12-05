# Logical Planning

This document explains how AstraDB converts validated SQL statements
into Calcite relational plans and how the current logical optimizer
rewrites those plans.

Logical planning describes **what relational operations are required**,
not the concrete runtime implementation used to perform them. Physical
operator selection and execution are covered in [Physical
Execution](physical-execution.md).

## 1. What is a logical plan?

A logical plan represents a SQL query as a tree of relational
operations. It is independent of the storage-level details used to
execute those operations.

For example:

``` sql
SELECT name
FROM users
WHERE id > 10;
```

A simplified logical tree is:

``` mermaid
flowchart TD
    A["LogicalProject: name"] --> B["LogicalFilter: id > 10"]
    B --> C["LogicalTableScan: users"]
```

Read the tree from the leaves upward:

1.  `LogicalTableScan` represents reading rows from `users`.
2.  `LogicalFilter` represents retaining rows for which `id > 10`.
3.  `LogicalProject` represents producing only the `name` column.

AstraDB uses Apache Calcite's `RelNode` hierarchy for these relational
expressions.

## 2. Creating the logical plan

The primary entry point is:

``` java
SqlPlan plan = new SqlPlanner().plan(sql, schema);
```

`SqlPlanner` performs the following steps:

1.  Creates a Calcite root schema.
2.  Adds the AstraDB schema adapter as the `ASTRA` default schema.
3.  Creates a Calcite `Planner`.
4.  Parses the SQL statement.
5.  Validates the parsed statement against the supplied schema.
6.  Classifies the validated statement.
7.  Converts supported statement types into a Calcite relational
    expression using `planner.rel(validatedStatement)`.
8.  Returns a `SqlPlan`.

The planner currently requests relational conversion for `SELECT`,
`UPDATE`, `DELETE`, and `MERGE`. `INSERT` is validated and classified,
but its `SqlPlan.logicalPlan()` is empty.

The planner closes the Calcite planner in a `finally` block.

## 3. Schema metadata used during planning

`SqlSchema` is the schema catalog supplied to the planner. It contains
`SqlTable` definitions, and each table contains `SqlColumn` definitions.

A column includes:

-   Name.
-   SQL type name.
-   Nullability.

`CalciteSchemaAdapter` exposes this metadata through Calcite's
`SchemaPlus` and `Table` abstractions. Its table implementation builds a
Calcite row type from the AstraDB column definitions.

Identifiers are normalized to uppercase when the adapter builds the
Calcite schema. `SqlSchema` also normalizes table and column names for
case-insensitive lookup.

This is a metadata adapter. It does not itself read table rows from
storage.

## 4. `SqlPlan` data model

`SqlPlan` is a Java record containing:

Field                  Meaning
  ---------------------- -----------------------------------------
`sql`                  Original SQL text
`statementType`        AstraDB classification of the statement
`validatedStatement`   Validated Calcite `SqlNode`
`logicalPlan`          Optional Calcite `RelNode`

The logical plan is optional because not every statement currently has a
relational conversion in `SqlPlanner`.

Keep the two representations distinct:

-   `validatedStatement` is the validated SQL syntax representation.
-   `logicalPlan` is the relational representation produced by Calcite.

For example, the INSERT executor uses the validated `SqlInsert` node
because the planner does not attach a relational plan for INSERT.

## 5. Common relational nodes

Calcite can represent a query using relational nodes such as:

Logical node         Relational meaning
  -------------------- ---------------------------------------
`LogicalTableScan`   Read from a table
`LogicalFilter`      Apply a predicate
`LogicalProject`     Select or compute output expressions
`LogicalJoin`        Combine two relational inputs
`LogicalAggregate`   Group rows and calculate aggregates
`LogicalSort`        Apply ordering and related row limits

Examples verified by AstraDB's planner and plan-explainer tests include:

### Projection and filter

``` sql
SELECT name FROM users WHERE id > 10;
```

Expected relational shape:

``` text
LogicalProject
  LogicalFilter
    LogicalTableScan
```

### Join

``` sql
SELECT users.name, orders.amount
FROM users
JOIN orders ON users.id = orders.user_id;
```

The generated plan contains a project, a logical join, and table scans
for both inputs.

### Aggregation

``` sql
SELECT user_id, COUNT(*)
FROM orders
GROUP BY user_id;
```

The generated plan contains a `LogicalAggregate` above a table scan.

### Sorting

``` sql
SELECT id, name
FROM users
ORDER BY name;
```

The generated plan contains a `LogicalSort` and a projection.

These examples describe relational plan shapes. They do not imply that
every possible expression or SQL clause is supported by the physical
translator.

## 6. Inspecting a logical plan

AstraDB provides `SqlPlanExplainer`:

``` java
SqlPlan plan = sqlPlanner.plan(
    "SELECT name FROM users WHERE id > 10",
    schema
);

String explanation = new SqlPlanExplainer().explain(plan);
System.out.println(explanation);
```

Internally, it calls:

``` java
RelOptUtil.toString(logicalPlan)
```

The resulting text is useful for checking whether Calcite produced the
expected relational operators.

The explainer requires a logical plan. Calling it for an INSERT plan,
whose logical plan is empty, throws `IllegalArgumentException`.

## 7. Logical optimization with HepPlanner

AstraDB's `SqlOptimizer` uses Calcite's `HepPlanner` (the heuristic
planner) with a configured `HepProgram`.

The default configuration enables four rewrite categories:

  ------------------------------------------------------------------------------
Configuration           Calcite rule                   Purpose
  ----------------------- ------------------------------ -----------------------
Filter/project          `FILTER_PROJECT_TRANSPOSE`     Move a filter through a
transpose                                              projection when the
rule's conditions allow
it

Project merge           `PROJECT_MERGE`                Combine consecutive
projections

Filter merge            `FILTER_MERGE`                 Combine consecutive
filters

Constant reduction      `FILTER_REDUCE_EXPRESSIONS`,   Simplify reducible
`PROJECT_REDUCE_EXPRESSIONS`   constant expressions
  ------------------------------------------------------------------------------

The defaults are defined by:

``` java
SqlOptimizationConfig.defaults()
```

All four options default to `true`. A caller can supply a custom
`SqlOptimizationConfig` to enable or disable individual rule groups.

### Example: constant reduction

Before optimization, a predicate may contain:

``` sql
WHERE id > 10 AND 1 = 1
```

The optimizer's constant-reduction rules can simplify the constant
expression `1 = 1`, leaving the effective predicate `id > 10`.

### Example: merging projections

Two consecutive project nodes can be combined into one project when the
Calcite rule applies. This avoids retaining redundant projection layers
in the logical tree.

### Example: merging filters

Consecutive filter nodes can be combined into one filter expression when
the rule applies.

The exact result depends on the relational tree and Calcite rule
semantics; the optimizer should not be described as applying arbitrary
rewrites.

## 8. Original and optimized plans

`SqlOptimizer.optimize(...)` returns a `SqlOptimizationResult`:

``` java
SqlOptimizationResult result = optimizer.optimize(plan);

RelNode original = result.originalPlan();
RelNode optimized = result.optimizedPlan();
```

The original plan is retained in the result so callers and tests can
compare the before and after representations.

The optimizer requires a non-null `SqlPlan` with a logical relational
plan. It rejects plans without one, such as the current INSERT plan.

AstraDB tests verify that the optimizer can:

-   Reduce constant expressions in filters.
-   Merge consecutive project nodes.
-   Merge consecutive filter nodes.
-   Transpose a filter below a project where applicable.
-   Respect disabled optimization rules.
-   Preserve the original relational plan in the result.

## 9. Important integration detail

The existence of `SqlOptimizer` does not mean that every SQL execution
automatically runs it.

In the current `SqlExecutionCoordinator` SELECT path, AstraDB calls
`SqlPlanner.plan(...)` and passes that plan to `PhysicalPlanTranslator`.
That method does not explicitly invoke `SqlOptimizer.optimize(...)`.

Therefore, distinguish these two facts:

-   Logical optimization is implemented as a component in `astra-sql`.
-   Automatic invocation of that optimizer in the SQL execution path is
    not established by the current coordinator implementation.

Similarly, cost-based join strategy selection occurs in the
query-executor translation path. It is a separate concern from the
heuristic rewrite rules described here.

## 10. Logical planning versus physical execution

  -----------------------------------------------------------------------
Logical planning                    Physical execution
  ----------------------------------- -----------------------------------
Uses Calcite `RelNode` trees        Uses AstraDB `PhysicalOperator`
trees

Describes relational operations     Defines how operations run

Uses Calcite relational rules       Uses AstraDB operator
implementations

Independent of concrete storage     Reads and stages data through
access                              transaction-backed access

Produces or rewrites a logical plan Translates and executes supported
plan nodes
  -----------------------------------------------------------------------

For example, a logical join says that two inputs must be joined. It does
not, by itself, say whether AstraDB will use a hash join or nested-loop
join. That decision belongs to the physical planning/execution layer.

## 11. Source code map

``` text
astra-sql/src/main/java/io/astradb/sql/
├── model/
│   ├── SqlPlan.java
│   ├── SqlSchema.java
│   ├── SqlTable.java
│   └── SqlColumn.java
├── validation/
│   └── CalciteSchemaAdapter.java
└── planning/
    ├── SqlPlanner.java
    ├── SqlOptimizer.java
    ├── SqlOptimizationConfig.java
    ├── SqlPlanExplainer.java
    └── SqlOptimizationResult.java
```

Useful tests:

``` text
astra-sql/src/test/java/io/astradb/sql/planning/
├── SqlPlannerTest.java
├── SqlOptimizerTest.java
└── SqlPlanExplainerTest.java
```

## 12. Related documentation

-   [SQL Processing](sql-processing.md) --- end-to-end SQL processing
    overview.
-   [Physical Execution](physical-execution.md) --- translation into
    AstraDB physical operators.
-   [Cost Model](../query-optimization/cost-model.md) --- cost estimates
    and join strategy selection.
-   [Cardinality
    Estimation](../query-optimization/cardinality-estimation.md) ---
    estimated row counts used by optimization components.
