# Statistics

This document describes AstraDB's current table and column statistics
model, how statistics are collected, how they are stored, and how the
query optimizer consumes them.

Statistics are estimates about table contents. They help the optimizer
estimate filter and join cardinalities and compare physical execution
strategies.

## 1. Statistics architecture

AstraDB separates the statistics contract from the implementation that
collects and stores statistics.

``` mermaid
flowchart TD
    A["SqlTable metadata"] --> B["StatisticsCollector"]
    C["Transaction snapshot"] --> B
    B --> D["TableStatistics"]
    D --> E["StatisticsService"]
    E --> F["StatisticsCatalog"]
    F --> G["StatisticsProvider"]
    G --> H["CardinalityEstimator"]
    H --> I["Cost estimation / join selection"]
```

The statistics model is in `astra-sql`. The collector, service, and
in-memory catalog are in `astra-query-executor`.

## 2. Statistics data model

### TableStatistics

`TableStatistics` represents statistics for one table.

  -----------------------------------------------------------------------
Field                               Meaning
  ----------------------------------- -----------------------------------
`rowCount`                          Estimated/current number of rows
represented by the statistics

`columnStatistics`                  Map of column names to
`ColumnStatistics`
  -----------------------------------------------------------------------

The constructor validates that: - Row count is not negative. - The map,
column names, and statistics are not null. - Column names are not
blank. - A column's null count does not exceed the table row count. -
Distinct non-null count does not exceed the number of non-null rows. -
Duplicate column names after case normalization are rejected.

Column names are normalized to uppercase using `Locale.ROOT`.
`findColumnStatistics` therefore performs case-insensitive lookup.

### ColumnStatistics

Each column currently stores four values:

Field             Meaning
  ----------------- ------------------------------------
`distinctCount`   Number of distinct non-null values
`nullCount`       Number of NULL values
`minValue`        Optional minimum numeric value
`maxValue`        Optional maximum numeric value

Minimum and maximum are represented by `BigDecimal` and are optional.
Both must either be present or absent.

The model validates non-negative distinct and null counts, checks that
minimum does not exceed maximum, and rejects range values when the
distinct count is zero.

**Important:** This is a compact statistics model. It does not currently
contain histograms, most-common values, per-value frequencies,
multi-column correlation statistics, or index statistics.

## 3. StatisticsProvider contract

`StatisticsProvider` is the abstraction used by estimation code to
retrieve table statistics:

``` java
public interface StatisticsProvider {
    Optional<TableStatistics> getTableStatistics(String tableName);
}
```

The result is optional because statistics may not have been collected
yet.

The interface documentation also establishes an important design
expectation: implementations should avoid doing a full table scan for
every statistics lookup. Collection and lookup are separate operations.

## 4. Collecting statistics

`StatisticsCollector` computes statistics from rows visible to a
supplied transaction.

Its main method is:

``` java
TableStatistics collect(
    SqlTable table,
    Transaction<String, RelationalRow> transaction
);
```

### Collection algorithm

At a high level, the collector:

1.  Creates one accumulator for every column in the `SqlTable`.
2.  Determines whether each declared column type is numeric.
3.  Scans the table through `TransactionBackedRelationalTableAccess`.
4.  Increments the table row count for each returned row.
5.  Passes each column value to that column's accumulator.
6.  Converts the accumulators into `ColumnStatistics`.
7.  Returns a `TableStatistics` object.

The collector uses the supplied transaction's visible rows. It does not
bypass transaction-backed table access and read directly from RocksDB.

### Numeric column detection

The collector recognizes these declared SQL type names as numeric:

-   `TINYINT`
-   `SMALLINT`
-   `INTEGER`
-   `INT`
-   `BIGINT`
-   `DECIMAL`
-   `NUMERIC`
-   `FLOAT`
-   `REAL`
-   `DOUBLE`

A precision/scale suffix is removed before matching. For example,
`DECIMAL(12, 2)` is normalized to `DECIMAL`.

Other SQL types still receive distinct and null counts, but no numeric
minimum or maximum is collected by this implementation.

### Accumulator behavior

For each value: - `null` increments `nullCount` and is not included in
the distinct set. - A non-null value is added to a `HashSet` used to
count distinct values. - For a recognized numeric column whose runtime
value is a `Number`, the collector attempts to convert it to
`BigDecimal`. - Numeric distinct keys use `stripTrailingZeros()`, so
numerically equivalent values such as `1`, `1.0`, and `1.00` can share a
distinct key. - Numeric minimum and maximum are updated using
`BigDecimal.compareTo`.

Non-finite `Double` and `Float` values are not converted to
`BigDecimal`; the original value remains the distinct key, but it does
not contribute to min/max.

### Example

Suppose a table contains:

    id    age city
  ---- ------ --------
     1     20 Delhi
     2     25 Mumbai
     3     20 Delhi
     4   NULL Pune

The collected table row count is `4`.

For `age`: - Distinct non-null values: `20`, `25` -
`distinctCount = 2` - `nullCount = 1` - `minValue = 20` -
`maxValue = 25`

For `city`: - Distinct non-null values: `Delhi`, `Mumbai`, `Pune` -
`distinctCount = 3` - `nullCount = 0` - Numeric min/max are absent.

This example illustrates the fields produced by the collector; it is not
a claim that the repository includes this exact table fixture.

## 5. Publishing and looking up statistics

### StatisticsCatalog

`StatisticsCatalog` is the current implementation of
`StatisticsProvider`.

It stores the latest statistics in a `ConcurrentHashMap`, keyed by
normalized table name.

Its operations are: - `updateTableStatistics(tableName, statistics)` ---
insert or replace the table's statistics. -
`getTableStatistics(tableName)` --- retrieve the latest statistics as an
`Optional`. - `removeTableStatistics(tableName)` --- remove one table's
statistics. - `clear()` --- remove all statistics.

Table names are trimmed and normalized to uppercase. The concurrent map
supports concurrent lookups and updates.

The catalog is in-memory only. Statistics are lost when the process
restarts, unless another persistence mechanism is added.

### StatisticsService

`StatisticsService` coordinates collection and publication.

``` java
TableStatistics analyzeTable(
    SqlTable table,
    Transaction<String, RelationalRow> transaction
);
```

The method: 1. Calls `StatisticsCollector.collect`. 2. Publishes the
returned statistics to `StatisticsCatalog` under the table name. 3.
Returns the collected statistics.

The service does not create or commit a transaction. Its caller must
supply an appropriate transaction.

## 6. Transaction consistency requirement

The `StatisticsService` contract explicitly requires the supplied
transaction to represent a committed, consistent view without
transaction-local pending mutations.

This matters because statistics are published into a catalog used by
later query planning. If a caller collects from a transaction containing
uncommitted writes and publishes those values, the catalog may describe
rows that never become committed.

A safe operational rule is:

-   Collect from a stable committed view.
-   Do not publish statistics derived from transaction-local uncommitted
    changes.
-   Re-run analysis after significant committed data changes when
    fresher estimates are needed.

The current service does not enforce that the supplied transaction is
committed or free of pending mutations. The caller is responsible for
satisfying the contract.

## 7. How the optimizer uses statistics

`CardinalityEstimator` consumes `TableStatistics` and can use them to
estimate:

-   Equality filters.
-   `IS NULL` filters.
-   Numeric range predicates.
-   Combined AND/OR predicates.
-   INNER and LEFT join cardinality.

Examples of how the stored fields help:

  -----------------------------------------------------------------------
Statistics                          Optimizer use
  ----------------------------------- -----------------------------------
`rowCount`                          Baseline number of rows

`distinctCount`                     Approximate equality selectivity
and join cardinality

`nullCount`                         Estimate `IS NULL` and exclude
nulls from equality estimates

`minValue`, `maxValue`              Approximate numeric range
selectivity
  -----------------------------------------------------------------------

If a table or column statistic is unavailable, the estimator uses
configured defaults or fallback assumptions.

For example, the default equality selectivity in `CardinalityEstimator`
is `0.1`. With a table row count of 10,000 and no column statistics, an
equality predicate is estimated to return approximately 1,000 rows.

This is a planning estimate, not the actual query result.

The detailed estimation formulas are covered in [Cardinality
Estimation](cardinality-estimation.md).

## 8. Current limitations

The implementation should be understood with these constraints:

1.  **Full table scan:** `StatisticsCollector` scans all
    transaction-visible rows to collect statistics.
2.  **Memory use:** Distinct values are accumulated in `HashSet`
    instances. Memory consumption can grow with the number of distinct
    values.
3.  **In-memory catalog:** `StatisticsCatalog` does not persist
    statistics across restarts.
4.  **No automatic refresh:** DML does not automatically update the
    statistics catalog.
5.  **No automatic scheduling:** Collection is explicit through
    `StatisticsService`.
6.  **Limited column profile:** The model stores distinct count, null
    count, and optional numeric min/max only.
7.  **No histograms or skew model:** Distribution estimates can be
    inaccurate for skewed data.
8.  **No multi-column correlation statistics:** Predicate independence
    assumptions may be wrong for correlated columns.
9.  **Caller-managed consistency:** The service relies on the caller to
    provide a committed, consistent transaction view.
10. **Potential numeric edge cases:** The collector's special
    normalization is applied to recognized numeric columns whose runtime
    values implement `Number`.

These limitations affect the accuracy and freshness of cardinality
estimates, and therefore can affect physical strategy decisions.

## 9. Source code map

``` text
astra-sql/src/main/java/io/astradb/sql/statistics/
├── ColumnStatistics.java
├── TableStatistics.java
└── StatisticsProvider.java

astra-query-executor/src/main/java/io/astradb/queryexecutor/statistics/
├── StatisticsCollector.java
├── StatisticsCatalog.java
└── StatisticsService.java

astra-query-executor/src/main/java/io/astradb/queryexecutor/storage/
└── TransactionBackedRelationalTableAccess.java
```

## 10. Related documentation

-   [Query Optimization Overview](overview.md) --- how statistics fit
    into logical and physical optimization.
-   [Cardinality Estimation](cardinality-estimation.md) --- formulas and
    fallback assumptions.
-   [Cost Model](cost-model.md) --- how estimated rows feed into
    relative execution costs.
-   [Physical Execution](../sql/physical-execution.md) --- physical
    operators and join strategy integration.
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
    --- transaction snapshots and pending mutations.
