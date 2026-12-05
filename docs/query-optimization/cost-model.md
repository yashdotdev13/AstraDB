# Cost Model

This document describes AstraDB's current relative cost model for
comparing physical query execution strategies, with a focus on INNER and
LEFT join algorithms.

The implementation is in `astra-sql`, under
`io.astradb.sql.planning.estimation`.

## 1. Why a cost model?

A query can often be executed using more than one physical algorithm.

For example, an INNER equi-join may be executed using: - A hash join. -
A nested loop join.

Both can produce the same logical result, but their CPU work and memory
requirements differ.

A cost model assigns estimated resource costs to candidate strategies.
The optimizer can then compare those estimates and select a strategy
according to its cost policy.

AstraDB's current costs are **relative estimates**, not measured
execution time, bytes of memory, or hardware-specific performance
predictions.

## 2. Cost model components

The current implementation has three main types:

Class                 Responsibility
  --------------------- ----------------------------------------------------
`CostEstimate`        Holds estimated CPU and memory costs
`CostModel`           Combines resource costs using configurable weights
`JoinCostEstimator`   Estimates costs for hash and nested loop joins

`CardinalityEstimator` supplies estimated output row counts to the join
cost estimator.

``` mermaid
flowchart TD
    A["TableStatistics"] --> B["CardinalityEstimator"]
    B --> C["Estimated output rows"]
    D["Left and right input row counts"] --> E["JoinCostEstimator"]
    C --> E
    E --> F["CostEstimate: CPU + memory"]
    F --> G["CostModel"]
    G --> H["Weighted total cost"]
    H --> I["Candidate strategy comparison"]
```

## 3. CostEstimate

`CostEstimate` is a Java record containing:

``` java
public record CostEstimate(double cpuCost, double memoryCost) {
}
```

Both values are relative units.

The constructor rejects: - Negative costs. - `NaN`. - Positive or
negative infinity.

Zero is valid. For example, joining two empty inputs can produce a zero
CPU and memory estimate.

The class does not assign physical units to the costs. A CPU cost of
1,000 does not mean 1,000 milliseconds, and a memory cost of 500 does
not mean 500 MB.

## 4. Weighted CostModel

`CostModel` combines CPU and memory estimates into one score:

\[ `\text{totalCost}`{=tex} = (`\text{cpuWeight}`{=tex}
`\times `{=tex}`\text{cpuCost}`{=tex}) + (`\text{memoryWeight}`{=tex}
`\times `{=tex}`\text{memoryCost}`{=tex}) \]

The default constructor uses:

Weight     Default
  -------- ---------
CPU            1.0
Memory         1.0

Therefore, the default calculation is simply:

\[ `\text{totalCost}`{=tex} = `\text{cpuCost}`{=tex} +
`\text{memoryCost}`{=tex} \]

### Example

Given:

-   CPU cost = 100
-   Memory cost = 50
-   CPU weight = 2
-   Memory weight = 3

\[ `\text{totalCost}`{=tex} = (2 `\times 100`{=tex}) + (3
`\times 50`{=tex}) = 350 \]

### Weight validation

Weights must be finite and non-negative. Both weights cannot be zero at
the same time.

A zero CPU weight means CPU cost does not affect the combined score. A
zero memory weight means memory cost does not affect the score.

The weights allow the scoring policy to express different priorities,
but they do not calibrate the underlying estimates against real hardware
measurements.

## 5. Hash join cost

`JoinCostEstimator.estimateHashJoin(leftRows, rightRows, outputRows)`
models the current hash join execution shape:

-   The right input is built into a hash table.
-   The left input is processed as the probe side.
-   Output rows are processed incrementally.

The estimated CPU cost is:

\[ C\_{cpu}\^{hash} = L + R + O \]

The estimated memory cost is:

\[ C\_{memory}\^{hash} = R \]

Where: - (L) = estimated left input rows - (R) = estimated right input
rows - (O) = estimated output rows

The memory formula models the right-side hash build. It does not
estimate actual bytes per entry, object overhead, hash-table capacity,
or key width.

### Example

For: - Left rows = 1,000 - Right rows = 500 - Output rows = 2,000

\[ C\_{cpu}\^{hash} = 1,000 + 500 + 2,000 = 3,500 \]

\[ C\_{memory}\^{hash} = 500 \]

The expected `CostEstimate` is `(3500, 500)`.

## 6. Nested loop join cost

`JoinCostEstimator.estimateNestedLoopJoin(leftRows, rightRows, outputRows)`
models the current nested loop execution shape:

-   Both inputs are materialized.
-   Every left-right row pair is evaluated against the join predicate.
-   The complete output is materialized.

The estimated CPU cost is:

\[ C\_{cpu}\^{nested} = (L `\times `{=tex}R) + O \]

The estimated memory cost is:

\[ C\_{memory}\^{nested} = L + R + O \]

### Example

For: - Left rows = 1,000 - Right rows = 500 - Output rows = 2,000

\[ C\_{cpu}\^{nested} = (1,000 `\times 500`{=tex}) + 2,000 = 502,000 \]

\[ C\_{memory}\^{nested} = 1,000 + 500 + 2,000 = 3,500 \]

The expected `CostEstimate` is `(502000, 3500)`.

This model makes the nested loop CPU estimate grow with the Cartesian
product of the input sizes.

## 7. Comparing the two algorithms

Using the previous examples and default weights:

Algorithm       CPU cost   Memory cost   Default total
  ------------- ---------- ------------- ---------------
Hash join          3,500           500           4,000
Nested loop      502,000         3,500         505,500

Under these estimates, hash join is substantially cheaper.

This is an illustrative comparison using the model's formulas. It is not
a benchmark result.

The two algorithms have different memory behavior: - Hash join's
estimated memory is based on the right/build input. - Nested loop's
estimated memory includes both inputs and the complete output.

The model does not currently consider alternative hash build-side
selection. The hash join estimate assumes the right side is the build
side, matching the current operator design.

## 8. Estimating join costs from table statistics

`JoinCostEstimator` also provides convenience methods that combine
cardinality estimation with physical cost estimation:

Method                          Output cardinality source   Physical algorithm
  ------------------------------- --------------------------- --------------------
`estimateInnerHashJoin`         `estimateInnerJoin`         Hash join
`estimateInnerNestedLoopJoin`   `estimateInnerJoin`         Nested loop
`estimateLeftNestedLoopJoin`    `estimateLeftJoin`          Nested loop

Each method accepts left and right `TableStatistics`, join-column names,
and a `CardinalityEstimator`.

The method first estimates output rows, then passes the table row counts
and output estimate to the corresponding physical cost formula.

This connects table statistics to physical algorithm comparison:

1.  Statistics provide row counts and column profiles.
2.  `CardinalityEstimator` predicts join output rows.
3.  `JoinCostEstimator` estimates resource costs for each candidate.
4.  `CostModel` combines CPU and memory into a comparable score.

## 9. Validation and numerical behavior

The join cost estimator validates: - Left and right row counts must not
be negative. - Output row count must be finite and non-negative.

The multiplication for nested loop CPU cost converts the left row count
to `double` before multiplication. This avoids overflowing a `long`
during the multiplication itself.

`CostEstimate` then validates that the resulting CPU and memory values
are finite and non-negative.

The tests include a large-input case with 100,000 rows on each side,
verifying a CPU estimate of 10,000,000,000.

## 10. Current integration scope

The cost model is part of AstraDB's query optimization implementation,
but its existence should not be confused with unrestricted cost-based
planning.

The current physical join strategy selection is limited: - Cost-based
selection applies to INNER single-column equi-joins when both inputs are
direct table scans and statistics are available. - When the required
statistics are missing, the translator falls back to hash join for this
supported INNER equi-join path. - Composite-key joins use hash join
rather than this statistics-driven comparison. - Non-equi INNER joins
and LEFT joins use nested loop join in the current translator path.

The logical optimizer and physical strategy selection are also separate
concerns. The current SQL coordinator SELECT path does not explicitly
invoke the logical `SqlOptimizer` before physical translation.

See [Physical Execution](../sql/physical-execution.md) and [Query
Optimization Overview](overview.md) for the integration boundaries.

## 11. Limitations and future improvements

The current cost model is intentionally small and should be treated as
an initial framework.

Important limitations:

1.  **Relative units only:** CPU and memory costs are not calibrated to
    milliseconds or bytes.
2.  **Simple CPU formulas:** The model does not account for CPU cache
    behavior, hashing overhead, comparisons, serialization, or
    expression complexity.
3.  **Simple memory formulas:** It does not model object sizes,
    hash-table load factor, key width, allocator overhead, or
    spill-to-disk behavior.
4.  **Fixed hash build side:** The hash join formula assumes the right
    side is built; it does not compare both possible build sides.
5.  **No I/O cost:** Storage reads, page/cache effects, and disk spill
    are not represented.
6.  **No network cost:** Distributed exchange, remote reads, and data
    movement are not represented.
7.  **Statistics quality matters:** Stale or inaccurate cardinality
    estimates can produce poor cost comparisons.
8.  **Limited operator coverage:** The documented cost estimator
    currently focuses on join algorithms rather than a complete cost
    model for every physical operator.
9.  **Weights are defaults, not tuning results:** The default CPU and
    memory weights have not been established through hardware-specific
    calibration.

Potential future improvements include calibrated operator costs,
memory-size estimates, build-side selection, I/O and network costs, and
broader physical operator costing. These are improvement directions, not
claims about current functionality.

## 12. Source code map

``` text
astra-sql/src/main/java/io/astradb/sql/planning/estimation/
├── CostEstimate.java
├── CostModel.java
├── JoinCostEstimator.java
└── CardinalityEstimator.java

astra-sql/src/test/java/io/astradb/sql/planning/estimation/
├── CostEstimateTest.java
├── CostModelTest.java
└── JoinCostEstimatorTest.java
```

## 13. Related documentation

-   [Query Optimization Overview](overview.md)
-   [Statistics](statistics.md)
-   [Cardinality Estimation](cardinality-estimation.md)
-   [Physical Execution](../sql/physical-execution.md)
-   [Join Benchmarks](../benchmarks/join-benchmarks.md)
