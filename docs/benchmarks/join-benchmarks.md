# JOIN Operator Benchmarks

This document describes the JMH benchmark comparing AstraDB's
`HashJoinOperator` and `NestedLoopJoinOperator`, the workloads used, the
measured results, and how to reproduce the run.

## 1. Objective

The benchmark evaluates two physical join implementations:

-   `HashJoinOperator`
-   `NestedLoopJoinOperator`

It compares: - Average operator execution time. - Normalized allocation
per operation. - Garbage-collection activity reported by the JMH GC
profiler.

The benchmark is intended to provide a reproducible baseline for the
current operator implementations. It is not a benchmark of the complete
SQL engine or a general performance guarantee.

## 2. Benchmark implementation

The benchmark is implemented in:

``` text
astra-benchmarks/
├── docs/
│   └── join-benchmark-report.md
├── results/
│   └── join-scenarios-final.json
└── src/main/java/io/astradb/benchmarks/join/
    └── JoinOperatorBenchmark.java
```

The module uses JMH 1.37. The benchmark class is annotated with:

Setting          Value
  ---------------- ------------------------------
Benchmark mode   Average time
Output unit      Microseconds per operation
Warmup           3 iterations, 1 second each
Measurement      5 iterations, 1 second each
Forks            2
State scope      Thread
GC profiler      Enabled for the reported run

The recorded environment was JDK 25.0.2, Java HotSpot 64-Bit Server VM.
This differs from the project's Java 21 target; when comparing future
results, record the exact JDK and machine configuration.

## 3. What one benchmark operation measures

Both benchmark methods call a shared `consume` method. It:

1.  Opens the physical operator.
2.  Iterates through every output row.
3.  Counts the output rows.
4.  Closes the `RowIterator`.
5.  Closes the operator in a `finally` block.

Input rows are generated once during trial setup. A fresh operator is
created at invocation setup, so the timed operation includes operator
execution and consumption, not input dataset generation.

The benchmark does **not** measure: - SQL parsing or validation. -
Logical or physical query planning. - Network communication. - Disk
I/O. - Concurrent query workloads. - End-to-end database request
latency.

Both implementations receive equivalent left and right input datasets
for each parameter combination.

## 4. Join algorithms under test

### 4.1 Hash Join

The benchmark constructs a `HashJoinOperator` with: - An in-memory left
input. - An in-memory right input. - A key extractor that reads column
zero from each input row.

The implementation builds a hash table from the right input, then probes
it using the left input. Probe-side results are produced incrementally
rather than materializing the complete join result first.

For a well-distributed equi-join, the expected algorithmic work is
approximately:

\[ O(L + R + O) \]

where: - (L) is the left input row count. - (R) is the right input row
count. - (O) is the output row count.

The output term matters: duplicate keys can produce many matching
combinations.

### 4.2 Nested Loop Join

The benchmark constructs a `NestedLoopJoinOperator` with a predicate
comparing the left key to the right key.

The current implementation materializes both inputs, evaluates candidate
left/right row pairs, and materializes matching output rows.

The pair-comparison work is:

\[ O(L `\times `{=tex}R) \]

This does not include the additional cost of constructing output rows
and allocating collections.

## 5. Workload design

The benchmark tests three input sizes, with the same number of rows on
each side:

-   100 rows per side.
-   1,000 rows per side.
-   10,000 rows per side.

It tests four key-distribution scenarios.

  -----------------------------------------------------------------------
Scenario                Key generation          Expected behavior
  ----------------------- ----------------------- -----------------------
`ONE_TO_ONE`            Both sides use key `i`  Every row matches one
row

`NO_MATCH`              Right key is            No keys overlap
`i + rowCount`

`PARTIAL_MATCH`         Right key is            Approximately half the
`i + rowCount / 2`      left keys match

`DUPLICATES`            Both sides use `i / 10` Each distinct key
occurs 10 times per
side
  -----------------------------------------------------------------------

The duplicate factor is fixed at 10 in the benchmark source.

### Expected output cardinality

    Rows per side   ONE_TO_ONE   NO_MATCH   PARTIAL_MATCH   DUPLICATES
  --------------- ------------ ---------- --------------- ------------
              100          100          0              50        1,000
            1,000        1,000          0             500       10,000
           10,000       10,000          0           5,000      100,000

For `DUPLICATES`, each distinct key has 10 rows on the left and 10 on
the right. That produces 100 joined pairs per distinct key. With
`N / 10` distinct keys, the total output is `10 × N`.

The benchmark validates output cardinality during trial setup for both
operators before measurement begins.

## 6. Execution-time results

The following values are average time per complete operator operation,
including consuming all output rows. Values are normalized to
microseconds for comparison.

    Rows per side Scenario           Hash Join   Nested Loop Join    Speedup
  --------------- --------------- ------------ ------------------ ----------
              100 ONE_TO_ONE         22.088 µs         692.997 µs      31.4×
              100 NO_MATCH           11.518 µs         760.219 µs      66.0×
              100 PARTIAL_MATCH      16.083 µs         779.304 µs      48.5×
              100 DUPLICATES         87.843 µs         672.921 µs       7.7×
            1,000 ONE_TO_ONE        211.684 µs          76.236 ms     360.2×
            1,000 NO_MATCH          120.596 µs          77.276 ms     640.7×
            1,000 PARTIAL_MATCH     175.409 µs          70.349 ms     401.1×
            1,000 DUPLICATES        856.806 µs          79.906 ms      93.3×
           10,000 ONE_TO_ONE          3.023 ms            7.441 s   2,461.4×
           10,000 NO_MATCH            1.567 ms            7.617 s   4,861.5×
           10,000 PARTIAL_MATCH       2.200 ms            6.872 s   3,123.3×
           10,000 DUPLICATES          9.837 ms            5.835 s     593.1×

Speedup is calculated as:

\[ `\text{Speedup}`{=tex} =
`\frac{\text{Nested Loop execution time}}`{=tex}
{`\text{Hash Join execution time}`{=tex}} \]

Hash Join is faster in all 12 tested workload/size combinations. The
largest reported speedup is approximately 4,861× for the
10,000-row-per-side `NO_MATCH` workload.

### Interpreting the result

The difference is consistent with the algorithms: - Hash Join builds a
lookup structure and probes it. - Nested Loop evaluates every possible
pair. - In a no-match workload, Hash Join still performs build and
lookup work but emits no rows. Nested Loop still checks every pair. -
Duplicate keys increase output generation for both algorithms. Hash Join
must still emit every matching pair, which explains why its duplicate
workload is more expensive than its one-to-one workload.

These are measurements of the current implementations under this
benchmark's controlled conditions, not a universal comparison of all
possible hash-join and nested-loop implementations.

## 7. Allocation results

The report records normalized allocation per operation for the
10,000-row-per-side workloads.

Scenario                Hash Join      Nested Loop Join
  --------------- ----------------- ---------------------
ONE_TO_ONE         7,730,773 B/op   20,000,994,266 B/op
NO_MATCH           5,811,163 B/op   20,000,825,322 B/op
PARTIAL_MATCH      6,771,167 B/op   20,000,580,474 B/op
DUPLICATES        24,600,884 B/op   20,001,786,189 B/op

The report attributes the large Nested Loop allocation to constructing
candidate combined rows while evaluating pairs and materializing the
matching output. Hash Join uses a hash table and incrementally produces
probe results, avoiding much of that candidate-row allocation.

The duplicate workload allocates more for Hash Join because it produces
100,000 output rows at this input size. Allocation is therefore
influenced by output cardinality, not just input size.

## 8. Garbage-collection observations

The benchmark report records these GC profiler observations for the
10,000-row-per-side run:

Scenario        Algorithm       GC count   GC time
  --------------- ------------- ---------- ---------
ONE_TO_ONE      Hash Join             68     86 ms
ONE_TO_ONE      Nested Loop          528    555 ms
NO_MATCH        Hash Join             90     92 ms
NO_MATCH        Nested Loop          475    464 ms
PARTIAL_MATCH   Hash Join             81     98 ms
PARTIAL_MATCH   Nested Loop          528    491 ms
DUPLICATES      Hash Join             73     76 ms
DUPLICATES      Nested Loop          396    762 ms

These are profiler observations for the benchmark run, not GC counts or
times per individual operation. GC behavior depends on heap sizing, JVM
version, machine resources, and other runtime conditions.

## 9. Limitations and interpretation

The report explicitly identifies these limitations:

-   Inputs are in-memory datasets.
-   Disk I/O and network communication are excluded.
-   Key distributions are controlled and limited to the four listed
    scenarios.
-   Skewed key distributions have not been evaluated.
-   Concurrent query execution has not been evaluated.
-   The benchmark compares current implementations with different
    materialization strategies.
-   Nested Loop measurements at larger input sizes have relatively wide
    confidence intervals.
-   Results are not universal performance guarantees.

Further experiments could include skewed keys, larger output
cardinalities, different key data types, larger inputs, and concurrent
workloads.

When publishing new results, keep the JDK, heap configuration, hardware,
JMH parameters, and benchmark source revision alongside the numbers.

## 10. Reproducing the benchmark

Run commands from the repository root in PowerShell.

### Build the benchmark module

``` powershell
.\mvnw.cmd -pl astra-benchmarks -am clean package -DskipTests
```

### Run all benchmark parameter combinations with GC profiling

``` powershell
java -jar astra-benchmarks\target\astra-benchmarks.jar `
  JoinOperatorBenchmark `
  -wi 3 -i 5 -f 2 `
  -prof gc `
  -rf json `
  -rff astra-benchmarks\target\join-scenarios-final.json
```

The JMH parameters in the source generate combinations of: - Two
benchmark methods. - Three row counts. - Four scenarios.

The result JSON contains the raw JMH measurements and secondary profiler
metrics. Keep generated result files separate from the checked-in
baseline until the new run has been reviewed.

## 11. Project interpretation

The benchmark supports using Hash Join for eligible equi-join workloads
in the current operator implementation. Nested Loop remains useful as a
general fallback for predicates or join forms not supported by the Hash
Join implementation.

The benchmark does not by itself prove that the SQL optimizer always
selects the best join plan, nor does it measure the complete SQL
execution pipeline. Join-strategy selection and its supported scope are
documented separately in:

-   [Physical Execution](../sql/physical-execution.md)
-   [Cost Model](../query-optimization/cost-model.md)
-   [Query Optimization Overview](../query-optimization/overview.md)

## 12. Source files and artifacts

  ----------------------------------------------------------------------------------------------------------------------------
Path                                                                                     Purpose
  ---------------------------------------------------------------------------------------- -----------------------------------
`astra-benchmarks/src/main/java/io/astradb/benchmarks/join/JoinOperatorBenchmark.java`   JMH benchmark implementation and
workload generation

`astra-benchmarks/pom.xml`                                                               JMH dependency and shaded benchmark
JAR configuration

`astra-benchmarks/docs/join-benchmark-report.md`                                         Human-readable benchmark report

`astra-benchmarks/results/join-scenarios-final.json`                                     Raw JMH result artifact
----------------------------------------------------------------------------------------------------------------------------

The checked-in report and raw JSON should be treated as the benchmark
baseline for this recorded run. Re-run the benchmark before making
claims about performance after operator or JVM changes.
