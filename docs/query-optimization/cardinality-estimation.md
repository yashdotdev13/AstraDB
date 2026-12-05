# Cardinality Estimation

This document explains how AstraDB estimates the number of rows produced
by filters and joins. These estimates are inputs to query cost
calculations and physical strategy selection.

The implementation lives in `astra-sql` under
`io.astradb.sql.planning.estimation`.

## 1. What is cardinality?

Cardinality is the number of rows produced by a relation or operation.

For example, a table may contain 100,000 rows, but:

``` sql
SELECT *
FROM employees
WHERE department_id = 10;
```

may return only 2,000 rows.

The optimizer needs an estimate of those 2,000 rows before execution. It
uses cardinality estimates to reason about the amount of work and memory
required by downstream operators.

An estimate is not the query result. It is a prediction based on
available statistics and assumptions.

## 2. Implementation overview

The central class is `CardinalityEstimator`.

It supports estimates for: - Equality predicates. - `IS NULL`. - Numeric
greater-than, less-than, and `BETWEEN`. - Combined AND/OR predicates. -
Multiple range predicates on the same column. - INNER equi-joins. - LEFT
equi-joins.

The estimator can receive a `StatisticsProvider`. If configured, it can
retrieve table statistics by table name for provider-backed equality and
`IS NULL` estimates.

``` mermaid
flowchart TD
    A["TableStatistics"] --> B["CardinalityEstimator"]
    C["ColumnStatistics"] --> B
    D["StatisticsProvider (optional)"] --> B
    B --> E["Estimated filter rows"]
    B --> F["Estimated join rows"]
    E --> G["Cost estimation"]
    F --> G
```

## 3. Default selectivity values

The no-argument constructor uses:

Setting                  Default
  ---------------------- ---------
Equality selectivity         0.1
NULL selectivity             0.1
Join selectivity             0.1

All configured selectivities must be finite values between `0.0` and
`1.0`, inclusive. Invalid values such as negative numbers, values above
one, and `NaN` are rejected.

The defaults are fallback assumptions. They are not measured properties
of a particular table.

## 4. Equality predicate estimation

### With column statistics

For an equality predicate on a column, when column statistics are
available:

\[ `\text{estimatedRows}`{=tex} =
`\frac{\text{rowCount} - \text{nullCount}}{\text{distinctCount}}`{=tex}
\]

If `distinctCount` is zero, the estimator returns zero.

This formula assumes values are uniformly distributed across the
distinct non-null values.

**Example**

Suppose: - Table rows = 10,000 - `department_id` null count = 200 -
`department_id` distinct count = 50

Then:

\[ `\frac{10,000 - 200}{50}`{=tex} = 196 \]

The estimated number of rows matching one department ID is 196.

### Without column statistics

If the column statistics are missing:

\[ `\text{estimatedRows}`{=tex} = `\text{rowCount}`{=tex}
`\times `{=tex}`\text{defaultEqualitySelectivity}`{=tex} \]

With the default selectivity of `0.1`, a 10,000-row table produces an
estimate of 1,000 rows.

A missing column statistic does not mean that the table itself has no
statistics; it means the requested column profile was unavailable.

## 5. IS NULL estimation

When column statistics are available, the estimator returns the recorded
`nullCount`.

When column statistics are missing:

\[ `\text{estimatedRows}`{=tex} = `\text{rowCount}`{=tex}
`\times `{=tex}`\text{defaultNullSelectivity}`{=tex} \]

With the default of `0.1`, a 10,000-row table is estimated to have 1,000
NULL values in the column.

## 6. Numeric range estimation

The estimator supports: - `column > value` - `column < value` -
`column BETWEEN lower AND upper`

Range estimation requires numeric min/max statistics. If the column
statistics or numeric range are unavailable, the implementation falls
back to:

\[ `\text{rowCount}`{=tex}
`\times `{=tex}`\text{defaultEqualitySelectivity}`{=tex} \]

This fallback uses the equality selectivity setting; there is no
separate configurable range selectivity in the current class.

### Uniform range assumption

For a non-constant numeric column, the estimator assumes values are
uniformly distributed between the recorded minimum and maximum.

Let:

-   \(m\) = minimum value
-   \(M\) = maximum value
-   \(N\) = number of non-null rows

For a greater-than predicate whose bound lies inside the range:

\[ `\text{selectivity}`{=tex} = `\frac{M - v}{M - m}`{=tex} \]

\[ `\text{estimatedRows}`{=tex} = N
`\times `{=tex}`\text{selectivity}`{=tex} \]

For a less-than predicate:

\[ `\text{selectivity}`{=tex} = `\frac{v - m}{M - m}`{=tex} \]

For an inclusive BETWEEN predicate, the bounds are clamped to the
observed min/max range:

\[ `\text{selectivity}`{=tex} =
`\frac{\text{effectiveUpper} - \text{effectiveLower}}{M-m}`{=tex} \]

The result is bounded between zero and the non-null row count.

### Worked example

Suppose: - Total rows = 10,000 - NULL values = 500 - Non-null rows =
9,500 - Minimum salary = 10,000 - Maximum salary = 100,000

For `salary > 55,000`:

\[ `\text{selectivity}`{=tex} =
`\frac{100,000 - 55,000}{100,000 - 10,000}`{=tex} = 0.5 \]

\[ `\text{estimatedRows}`{=tex} = 9,500 `\times 0.5`{=tex} = 4,750 \]

The current tests verify this estimate.

For `salary BETWEEN 30,000 AND 70,000`:

\[ `\text{selectivity}`{=tex} =
`\frac{70,000 - 30,000}{100,000 - 10,000}`{=tex} = 0.4444`\ldots`{=tex}
\]

\[ `\text{estimatedRows}`{=tex} `\approx 9`{=tex},500
`\times 0.4444`{=tex} = 4,222.22 \]

### Boundary and special cases

The implementation handles several cases explicitly:

-   If there are no distinct non-null values, the estimate is zero.
-   If minimum equals maximum, all non-null rows either match or do not
    match based on the predicate bound.
-   A greater-than bound at or above the maximum returns zero.
-   A less-than bound at or below the minimum returns zero.
-   A range outside the observed domain returns zero where appropriate.
-   `BETWEEN` is inclusive.
-   Equal BETWEEN bounds are treated as an equality-like estimate:
    non-null rows divided by distinct count, provided the value is
    within the min/max domain.
-   A lower BETWEEN bound greater than its upper bound is rejected.

## 7. Combining predicates

### AND

For two predicate estimates (A) and (B) over a table with (T) rows, the
estimator uses an independence assumption:

\[ `\text{AND rows}`{=tex} = `\frac{A \times B}{T}`{=tex} \]

Example: - Table rows = 10,000 - Predicate A estimate = 4,000 -
Predicate B estimate = 2,000

\[ `\frac{4,000 \times 2,000}{10,000}`{=tex} = 800 \]

This assumes the predicates are statistically independent. Real columns
can be correlated, so the estimate may be inaccurate.

### OR

The estimator first estimates the intersection using the same
independence assumption, then applies inclusion-exclusion:

\[ `\text{intersection}`{=tex} = `\frac{A \times B}{T}`{=tex} \]

\[ `\text{OR rows}`{=tex} = A + B - `\text{intersection}`{=tex} \]

For the same example:

\[ 4,000 + 2,000 - 800 = 5,200 \]

The result is clamped to the interval from zero to the table row count.

The estimator rejects predicate row estimates that are negative,
non-finite, or greater than the table's total row count.

## 8. Combining range predicates on the same column

The class also has dedicated methods for AND and OR combinations of
ranges on one column.

### AND of ranges

For AND, the estimator computes the intersection: - The effective lower
bound is the greater of the two lower bounds. - The effective upper
bound is the smaller of the two upper bounds. - If the effective lower
bound exceeds the effective upper bound, the intersection is empty and
the estimate is zero. - Otherwise, the resulting range is estimated
using the numeric range logic.

Unbounded lower or upper bounds are supported.

### OR of ranges

For OR, the estimator: 1. Clamps each range to the observed min/max
domain. 2. Calculates the width of each range. 3. Calculates the overlap
width. 4. Uses inclusion-exclusion on the widths. 5. Multiplies the
resulting selectivity by the non-null row count.

This avoids counting overlapping portions twice under the
uniform-distribution assumption.

If numeric range statistics are unavailable, the implementation uses the
default equality-selectivity fallback.

## 9. INNER equi-join estimation

For an INNER equi-join, when both join-column statistics are available,
the estimator uses:

\[ `\text{estimatedRows}`{=tex} = `\frac{L_{nn} \times R_{nn}}`{=tex}
{`\max`{=tex}(D_L, D_R)} \]

Where: - (L\_{nn}) = left non-null row count - (R\_{nn}) = right
non-null row count - (D_L) = left distinct count - (D_R) = right
distinct count

The estimator excludes NULL join keys because SQL equality joins do not
match NULL to NULL.

It assumes uniform distribution and that the smaller distinct-value
domain is contained in the larger domain.

**Example**

Left table: - 10,000 rows - 200 NULL join keys - 100 distinct non-null
keys

Right table: - 100 rows - 0 NULL join keys - 100 distinct non-null keys

\[ `\frac{9,800 \times 100}{\max(100,100)}`{=tex} = 9,800 \]

If either join-column statistic is missing, the estimator uses:

\[ L `\times `{=tex}R
`\times `{=tex}`\text{defaultJoinSelectivity}`{=tex} \]

With the default join selectivity of `0.1`, a 100-row left table and a
50-row right table produce a fallback estimate of 500 rows.

If either available join column has zero distinct values, the INNER join
estimate is zero.

## 10. LEFT equi-join estimation

A LEFT JOIN must preserve all left-side rows, including rows with no
matching right-side key.

When both join-column statistics are available, the estimator first
computes the INNER join estimate. It then estimates the fraction of
left-side distinct keys that match:

\[ `\text{matchingKeyFraction}`{=tex} =
`\min`{=tex}`\left`{=tex}(1,`\frac{D_R}{D_L}`{=tex}`\right`{=tex}) \]

\[ `\text{matchedLeftRows}`{=tex} = L\_{nn}
`\times `{=tex}`\text{matchingKeyFraction}`{=tex} \]

\[ `\text{unmatchedLeftRows}`{=tex} = L - `\text{matchedLeftRows}`{=tex}
\]

Finally:

\[ `\text{LEFT JOIN rows}`{=tex} = `\text{INNER JOIN rows}`{=tex} +
`\text{unmatchedLeftRows}`{=tex} \]

This is an approximation based on uniform distribution and
domain-containment assumptions.

Special cases: - An empty left table produces zero. - If either join
column has zero distinct values, the estimate is the full left row
count. - If either join-column statistic is missing, the fallback is the
greater of the left row count and the fallback INNER estimate.

## 11. StatisticsProvider integration

`CardinalityEstimator` can be constructed with a `StatisticsProvider`.

The provider-backed methods currently exposed are: -
`estimateEqualityFilter(tableName, columnName)` -
`estimateIsNullFilter(tableName, columnName)`

They return `OptionalDouble`: - A value when a provider is configured
and table statistics are found. - Empty when no provider is configured
or the table statistics are unavailable.

The overloads that accept `TableStatistics` directly perform the
estimate from the supplied object.

## 12. Important assumptions and limitations

Cardinality estimates are approximate. Current limitations include:

1.  **Uniform distribution:** Equality and range estimates assume values
    are evenly distributed.
2.  **Range distribution:** Numeric range estimates use only min/max,
    not a histogram.
3.  **Predicate independence:** AND/OR estimates assume independent
    predicates.
4.  **Join domain containment:** Join estimation assumes the smaller
    distinct-key domain is contained in the larger one.
5.  **No skew statistics:** Heavy hitters and highly uneven value
    frequencies are not represented.
6.  **No column correlation statistics:** Correlated predicates can be
    badly estimated.
7.  **Fallback constants:** Missing statistics use configurable
    selectivity defaults.
8.  **Limited provider convenience methods:** The provider-backed API
    currently exposes equality and `IS NULL` estimates; other estimates
    take explicit `TableStatistics`.
9.  **Estimates are not execution measurements:** They should not be
    interpreted as guaranteed output row counts.

These assumptions explain why statistics freshness and quality matter.
Better statistics can improve estimates, but the current model cannot
represent every data distribution.

## 13. Source code map

``` text
astra-sql/src/main/java/io/astradb/sql/planning/estimation/
├── CardinalityEstimator.java
├── CostEstimate.java
├── CostModel.java
└── JoinCostEstimator.java

astra-sql/src/test/java/io/astradb/sql/planning/estimation/
├── CardinalityEstimatorTest.java
├── CardinalityEstimatorRangeTest.java
├── CardinalityEstimatorCompoundPredicateTest.java
├── CardinalityEstimatorJoinTest.java
└── CardinalityEstimatorSameColumnTest.java
```

The tests are useful executable examples for fallback selectivity, range
boundaries, predicate combination, NULL handling, and join estimation.

## 14. Related documentation

-   [Query Optimization Overview](overview.md)
-   [Statistics](statistics.md)
-   [Cost Model](cost-model.md)
-   [Physical Execution](../sql/physical-execution.md)
