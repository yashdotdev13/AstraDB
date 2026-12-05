# Query Optimization Overview

This document explains the query-optimization components currently
present in AstraDB: logical rewrite rules, table and column statistics,
cardinality estimation, relative cost estimation, and the limited
cost-based join-strategy selection used by physical-plan translation.

The implementation is evolving. This page distinguishes implemented
components from the places where they are currently connected to SQL
execution.

## 1. Why query optimization matters

A SQL statement describes the result the user wants, not necessarily the
most efficient way to produce it.

For example:

``` sql
SELECT *
FROM orders
WHERE customer_id = 42;
```

The engine could scan every row and then apply the predicate. A more
efficient plan may reduce the number of rows as early as possible.

For joins, the same logical result may be produced using different
algorithms. A Hash Join and a Nested Loop Join have different CPU and
memory characteristics. The optimizer needs estimates to make an
informed choice.

AstraDB has several building blocks for this work:

``` mermaid
flowchart TD
    A["SQL / Calcite logical plan"] --> B["Logical rewrite optimizer"]
    C["Table and column statistics"] --> D["Cardinality estimator"]
    D --> E["Cost estimators"]
    E --> F["Cost model"]
    B --> G["Optimized logical plan"]
    F --> H["Physical strategy selection"]
    G --> I["Physical plan translation"]
    H --> I
    I --> J["Physical operators"]
```

This diagram represents the optimization capabilities and their intended
relationship. It should not be read as proof that every stage is
automatically invoked for every SQL query today.

## 2. Two different optimization concerns

AstraDB separates two concepts.

### Logical optimization

Logical optimization rewrites a relational plan while preserving its
meaning.

Examples: - Move a filter through a projection when the rewrite is
valid. - Merge consecutive projections. - Merge consecutive filters. -
Reduce constant expressions.

These transformations operate on Calcite relational nodes. They do not
directly choose Hash Join versus Nested Loop Join.

### Physical strategy selection

Physical strategy selection chooses an execution algorithm for a logical
operation.

For example: - Hash Join for an eligible INNER equi-join. - Nested Loop
Join for a LEFT JOIN or an unsupported INNER join predicate.

This decision is made in the query executor's physical-plan translation
path. It can use statistics and cost estimates for a constrained set of
join inputs.

## 3. Logical optimizer

The logical optimizer is implemented in `astra-sql` by:

-   `SqlOptimizer`
-   `SqlOptimizationConfig`
-   `SqlOptimizationResult`

`SqlOptimizer` uses Apache Calcite's `HepPlanner` and a configured
`HepProgram`.

The default configuration enables four groups of rules:

  ---------------------------------------------------------------------------------------
Configuration                    Calcite rule                   Purpose
  -------------------------------- ------------------------------ -----------------------
`enableFilterProjectTranspose`   `FILTER_PROJECT_TRANSPOSE`     Rewrites filter/project
ordering where valid

`enableProjectMerge`             `PROJECT_MERGE`                Merges consecutive
projections

`enableFilterMerge`              `FILTER_MERGE`                 Merges consecutive
filters

`enableConstantReduction`        `FILTER_REDUCE_EXPRESSIONS`,   Reduces constant
`PROJECT_REDUCE_EXPRESSIONS`   expressions in filters
and projections
  ---------------------------------------------------------------------------------------

All four options are enabled by `SqlOptimizationConfig.defaults()`.

The optimizer returns a `SqlOptimizationResult` containing both the
original and optimized relational plans. This allows callers and tests
to compare the result of the rewrite process.

### Important integration status

`SqlOptimizer` exists and can optimize a `SqlPlan`, but the current
`SqlExecutionCoordinator` SELECT path does not explicitly call it. The
coordinator plans the SQL and passes the resulting plan to
`PhysicalPlanTranslator`.

Therefore, do not assume these logical rewrite rules are automatically
applied to every query executed through the current coordinator.

## 4. Statistics model

The statistics contract lives in `astra-sql`.

### TableStatistics

`TableStatistics` describes a table using:

-   `rowCount`: estimated number of rows.
-   `columnStatistics`: statistics indexed by column name.

Column names are normalized for case-insensitive lookup.

### ColumnStatistics

`ColumnStatistics` currently records:

-   `distinctCount`: number of distinct non-null values.
-   `nullCount`: number of null values.
-   `minValue`: optional minimum numeric value.
-   `maxValue`: optional maximum numeric value.

The minimum and maximum values are represented as `BigDecimal` and may
be absent for non-numeric columns or when range information is
unavailable.

### StatisticsProvider

`StatisticsProvider` is the abstraction used by estimation code to
retrieve table statistics:

``` java
Optional<TableStatistics> getTableStatistics(String tableName);
```

An empty result means that statistics are not available for that table.
Estimation code must be able to handle this case.

## 5. Collecting statistics

The query executor provides:

-   `StatisticsCollector`
-   `StatisticsCatalog`
-   `StatisticsService`

### StatisticsCollector

`StatisticsCollector.collect(table, transaction)` scans the rows visible
to the supplied transaction and computes:

1.  Total row count.
2.  Null count for each column.
3.  Distinct non-null value count for each column.
4.  Minimum and maximum values for supported numeric column types.

Numeric values are normalized through `BigDecimal` when building
distinct-value keys, so values such as integer `1` and decimal `1.0` can
be treated as the same numeric value for the statistics collector.

Collection performs a full table scan. It is intended to be explicitly
invoked, not performed on every query optimization.

### StatisticsCatalog

`StatisticsCatalog` is a thread-safe, in-memory implementation of
`StatisticsProvider`.

It stores the latest `TableStatistics` per normalized table name and
supports: - Updating a table's statistics. - Looking up statistics. -
Removing one table's statistics. - Clearing the catalog.

The catalog is currently in memory; this implementation does not persist
statistics across process restarts.

### StatisticsService

`StatisticsService.analyzeTable(table, transaction)` coordinates
collection and publication:

1.  Collect statistics from the supplied transaction's visible rows.
2.  Update the catalog for the table.
3.  Return the collected statistics.

The supplied transaction is expected to represent a committed,
consistent view without transaction-local pending mutations. The caller
is responsible for providing that view.

A typical explicit analysis flow is:

``` java
TableStatistics statistics = statisticsService.analyzeTable(table, committedView);
```

This is an API-level example; the exact construction and lifecycle of
`committedView` depend on the transaction integration in the
application.

## 6. Cardinality estimation

Cardinality estimation predicts how many rows an operation will produce.

AstraDB's `CardinalityEstimator` supports estimates for several basic
predicates and joins.

### Equality filter

If column statistics are available, equality estimation uses:

\[ `\text{estimated rows}`{=tex} =
`\frac{\text{row count} - \text{null count}}{\text{distinct count}}`{=tex}
\]

If column statistics are missing, the configured default equality
selectivity is used. The default is `0.1` (10%).

If the distinct count is zero, the estimate is zero.

### IS NULL filter

When column statistics are available:

\[ `\text{estimated rows}`{=tex} = `\text{null count}`{=tex} \]

When statistics are missing, the default null selectivity is used. The
default is `0.1`.

### Numeric range filters

For numeric `>` and `<` predicates, the estimator uses minimum and
maximum values when available. It approximates selectivity by assuming
values are distributed uniformly across the observed numeric range.

For `BETWEEN`, the estimator uses an inclusive range. If useful range
statistics are unavailable, it falls back to the configured default
equality selectivity.

This is an approximation. Real-world data can be skewed, clustered, or
concentrated around particular values.

### Combining predicates

The estimator also provides methods for combining row estimates: - AND
uses an independence-style estimate based on the product of the two
predicate estimates divided by the table row count. - OR estimates the
union by subtracting the estimated intersection.

These formulas are useful approximations, but the independence
assumption may be inaccurate when predicates are correlated.

### Join cardinality

`CardinalityEstimator` also estimates INNER and LEFT join output
cardinality using available table and column statistics, with a default
join selectivity when statistics are missing.

Treat these values as estimates, not guaranteed result counts.

## 7. Cost estimation

AstraDB represents a cost estimate using:

``` java
public record CostEstimate(double cpuCost, double memoryCost) {}
```

These values are relative units. They are not measured milliseconds,
bytes, or actual runtime resource consumption.

### CostModel

`CostModel` calculates a weighted total:

\[ `\text{total cost}`{=tex} = (`\text{CPU weight}`{=tex}
`\times `{=tex}`\text{CPU cost}`{=tex}) + (`\text{memory weight}`{=tex}
`\times `{=tex}`\text{memory cost}`{=tex}) \]

The default weights are: - CPU: `1.0` - Memory: `1.0`

Custom weights can be supplied when constructing the model.

### JoinCostEstimator

The current join cost estimator compares Hash Join and Nested Loop Join.

Hash Join estimate:

\[ `\text{CPU}`{=tex} = L + R + O \]

\[ `\text{Memory}`{=tex} = R \]

Nested Loop Join estimate:

\[ `\text{CPU}`{=tex} = (L `\times `{=tex}R) + O \]

\[ `\text{Memory}`{=tex} = L + R + O \]

Where: - (L) = estimated left input rows. - (R) = estimated right input
rows. - (O) = estimated output rows.

These formulas reflect the current implementation's assumptions: Hash
Join builds a hash table from the right input, while Nested Loop Join
materializes both inputs and the output.

## 8. Join strategy selection

`JoinStrategySelector` compares the weighted cost estimates and chooses
the lower-cost strategy.

If both strategies have equal weighted cost, it prefers Hash Join.

The selector itself does not decide whether a join is eligible for a
strategy. Eligibility checks are performed by `PhysicalPlanTranslator`.

### Current integration scope

The physical translator currently applies cost-based selection only when
all of these conditions are met:

-   The join is an INNER JOIN.
-   The condition is a supported single-column equi-join.
-   Both inputs are direct table scans.
-   Statistics are available for both tables.

When those conditions are not met: - An eligible INNER equi-join
defaults to Hash Join. - Composite-key equi-joins use Hash Join rather
than the current CBO path. - Unsupported INNER join predicates use
Nested Loop Join. - LEFT JOIN uses Nested Loop Join.

The current translator does not use the CBO to reorder arbitrary joins
or choose a build side. Hash Join uses the right input as its build
side.

## 9. Current limitations and engineering considerations

The current implementation provides a foundation, but several
limitations should remain visible in design discussions:

1.  **Statistics are in-memory.** `StatisticsCatalog` does not persist
    collected statistics across restarts.
2.  **Collection scans the table.** `StatisticsCollector` performs a
    full scan and should be invoked deliberately.
3.  **Statistics can become stale.** The current DML path does not
    automatically refresh catalog statistics.
4.  **No automatic ANALYZE scheduling.** Statistics collection and
    publication are explicit service operations.
5.  **Estimates are approximate.** Uniform-distribution and
    predicate-independence assumptions can be inaccurate for skewed or
    correlated data.
6.  **Cost units are relative.** The cost model has not been established
    as a calibrated prediction of actual latency or memory use.
7.  **CBO integration is narrow.** Current physical selection is limited
    to single-column INNER equi-joins over direct table scans with
    available statistics.
8.  **Logical optimization is not wired into the coordinator's SELECT
    path.** The optimizer can be called explicitly, but the current
    coordinator does not invoke it automatically.

In particular, statistics should be collected from a committed,
consistent view. Publishing statistics computed from uncommitted
transaction-local changes could make the catalog describe data that is
not committed.

## 10. Source code map

``` text
astra-sql/src/main/java/io/astradb/sql/
├── planning/
│   ├── SqlOptimizer.java
│   ├── SqlOptimizationConfig.java
│   └── estimation/
│       ├── CardinalityEstimator.java
│       ├── CostEstimate.java
│       ├── CostModel.java
│       └── JoinCostEstimator.java
└── statistics/
    ├── ColumnStatistics.java
    ├── StatisticsProvider.java
    └── TableStatistics.java

astra-query-executor/src/main/java/io/astradb/queryexecutor/
├── statistics/
│   ├── StatisticsCatalog.java
│   ├── StatisticsCollector.java
│   └── StatisticsService.java
└── plan/
    ├── PhysicalPlanTranslator.java
    └── JoinStrategySelector.java
```

## 11. Related documentation

-   [Logical Planning](../sql/logical-planning.md) --- Calcite
    relational plans and logical rewrite rules.
-   [Physical Execution](../sql/physical-execution.md) --- physical
    operators and join implementation.
-   [SQL Processing](../sql/sql-processing.md) --- SQL execution
    pipeline.
-   [Join Benchmarks](../benchmarks/join-benchmarks.md) --- benchmark
    methodology and results.
