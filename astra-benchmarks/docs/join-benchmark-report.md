
# ASTRA-DB Join Operator Benchmark Report

## 1. Overview

This report compares the performance of two physical join operators implemented in ASTRA-DB:

- Hash Join
- Nested Loop Join

The objective is to evaluate execution time, memory allocation, and garbage collection behavior under different input sizes and join-key distributions.

The benchmark uses JMH (Java Microbenchmark Harness).

## 2. Benchmark Environment

| Property | Configuration |
|---|---|
| Benchmark framework | JMH |
| JMH version | 1.37 |
| Benchmark mode | Average Time |
| Output unit | Microseconds per operation |
| Warmup iterations | 3 |
| Measurement iterations | 5 |
| Forks | 2 |
| GC profiler | Enabled |
| JVM | JDK 25.0.2 |
| Blackhole mode | Compiler Blackholes |

Each measurement has 10 samples across the two forks.

## 3. Benchmark Methodology

Each benchmark operation:

1. Opens the physical operator.
2. Consumes every output row.
3. Counts the produced rows.
4. Closes the iterator and operator.

Input data is generated during trial setup. Operator instances are created at invocation setup.

The benchmark measures complete operator execution and result consumption. It does not measure SQL parsing, query planning, network communication, or disk I/O.

Both operators receive equivalent input datasets for each scenario.

## 4. Join Algorithms

### 4.1 Hash Join

The Hash Join implementation:

1. Reads the right-side input and builds a hash table.
2. Reads the left-side input incrementally.
3. Looks up matching keys in the hash table.
4. Emits matching rows.

The optimized implementation streams probe-side results rather than materializing the entire result set.

Expected average complexity for a well-distributed equi-join is approximately O(L + R + O), where L and R are input sizes and O is output cardinality.

### 4.2 Nested Loop Join

The Nested Loop Join implementation:

1. Materializes both input datasets.
2. Iterates through every left-side and right-side row combination.
3. Creates combined candidate rows.
4. Evaluates the join predicate.
5. Materializes the matching output.

Its comparison complexity is O(L × R), excluding output and allocation costs.

## 5. Workload Scenarios

Each input size represents the number of rows on each side of the join.

| Scenario | Dataset behavior | Expected output |
|---|---|---|
| ONE_TO_ONE | Identical unique keys on both sides | N |
| NO_MATCH | Left and right keys do not overlap | 0 |
| PARTIAL_MATCH | Approximately half of left-side keys match | N / 2 |
| DUPLICATES | Each key occurs 10 times on both sides | 10 × N |

For the duplicate scenario, each distinct key produces 10 × 10 matching combinations.

### Expected output cardinalities

| Rows per side | ONE_TO_ONE | NO_MATCH | PARTIAL_MATCH | DUPLICATES |
|---:|---:|---:|---:|---:|
| 100 | 100 | 0 | 50 | 1,000 |
| 1,000 | 1,000 | 0 | 500 | 10,000 |
| 10,000 | 10,000 | 0 | 5,000 | 100,000 |

Both implementations validate their output cardinality during trial setup.

## 6. Execution Time Results

All values are average time per operation.

| Rows per side | Scenario | Hash Join | Nested Loop Join | Speedup |
|---:|---|---:|---:|---:|
| 100 | ONE_TO_ONE | 22.088 µs | 692.997 µs | 31.4x |
| 100 | NO_MATCH | 11.518 µs | 760.219 µs | 66.0x |
| 100 | PARTIAL_MATCH | 16.083 µs | 779.304 µs | 48.5x |
| 100 | DUPLICATES | 87.843 µs | 672.921 µs | 7.7x |
| 1,000 | ONE_TO_ONE | 211.684 µs | 76.236 ms | 360.2x |
| 1,000 | NO_MATCH | 120.596 µs | 77.276 ms | 640.7x |
| 1,000 | PARTIAL_MATCH | 175.409 µs | 70.349 ms | 401.1x |
| 1,000 | DUPLICATES | 856.806 µs | 79.906 ms | 93.3x |
| 10,000 | ONE_TO_ONE | 3.023 ms | 7.441 s | 2,461.4x |
| 10,000 | NO_MATCH | 1.567 ms | 7.617 s | 4,861.5x |
| 10,000 | PARTIAL_MATCH | 2.200 ms | 6.872 s | 3,123.3x |
| 10,000 | DUPLICATES | 9.837 ms | 5.835 s | 593.1x |

Speedup is calculated as:

Nested Loop execution time / Hash Join execution time.

## 7. Memory Allocation Results

Normalized allocation per operation at 10,000 rows per input:

| Scenario | Hash Join | Nested Loop Join |
|---|---:|---:|
| ONE_TO_ONE | 7,730,773 B | 20,000,994,266 B |
| NO_MATCH | 5,811,163 B | 20,000,825,322 B |
| PARTIAL_MATCH | 6,771,167 B | 20,000,580,474 B |
| DUPLICATES | 24,600,884 B | 20,001,786,189 B |

Hash Join allocates substantially less memory in every tested scenario.

The difference is primarily explained by the Nested Loop implementation creating combined candidate rows for every pair of input rows, while Hash Join uses a hash table and incrementally produces probe results.

## 8. Garbage Collection Results

GC profiler observations at 10,000 rows per input:

| Scenario | Algorithm | GC Count | GC Time |
|---|---|---:|---:|
| ONE_TO_ONE | Hash Join | 68 | 86 ms |
| ONE_TO_ONE | Nested Loop | 528 | 555 ms |
| NO_MATCH | Hash Join | 90 | 92 ms |
| NO_MATCH | Nested Loop | 475 | 464 ms |
| PARTIAL_MATCH | Hash Join | 81 | 98 ms |
| PARTIAL_MATCH | Nested Loop | 528 | 491 ms |
| DUPLICATES | Hash Join | 73 | 76 ms |
| DUPLICATES | Nested Loop | 396 | 762 ms |

These GC counts and times are profiler observations for the benchmark run, not per-operation values.

## 9. Analysis

### Execution time

Hash Join consistently outperforms the current Nested Loop implementation.

The difference becomes substantially larger as input size increases because Nested Loop examines every possible pair, while Hash Join performs hash-based lookups.

### Allocation behavior

Nested Loop has substantial allocation overhead because it creates combined candidate rows while evaluating pairs and materializes its output.

Hash Join avoids much of this work through its hash-based build and streaming probe design.

### Duplicate keys

Duplicate keys increase Hash Join output-generation costs because every matching combination must be emitted.

Nevertheless, Hash Join remains substantially faster and allocates considerably less memory than Nested Loop in the tested duplicate workload.

### No-match workload

Hash Join performs especially well when no keys match. It builds the hash table, probes it, and emits no output rows.

Nested Loop still evaluates all left/right combinations.

## 10. Limitations

These results should be interpreted within the tested environment and workload.

- Inputs are in-memory datasets.
- The benchmark does not include disk I/O or network communication.
- The dataset uses controlled key distributions.
- Skewed key distributions have not yet been evaluated.
- Concurrent query execution has not been evaluated.
- The benchmark compares the current implementations, including their different materialization strategies.
- Nested Loop results at larger input sizes have relatively wide confidence intervals.
- Results should not be treated as universal performance guarantees.

Further testing should include skewed keys, larger output cardinalities, different data types, and concurrent workloads.

## 11. Reproduction

Build the benchmark:

```powershell
.\mvnw.cmd -pl astra-benchmarks -am clean package -DskipTests
```

Run the full benchmark with GC profiling:

```powershell
java -jar astra-benchmarks\target\astra-benchmarks.jar `
  JoinOperatorBenchmark `
  -wi 3 -i 5 -f 2 `
  -prof gc `
  -rf json `
  -rff astra-benchmarks\target\join-scenarios-final.json
```

The benchmark results should be compared using the same JVM, benchmark configuration, and Blackhole mode.

## 12. Conclusion

The benchmark demonstrates that the Hash Join implementation provides substantially better execution time and allocation behavior than the current Nested Loop implementation across all four tested workloads.

At 10,000 rows per input, the measured speedups range from approximately 593x to 4,862x.

The results support using Hash Join for eligible equi-join workloads while retaining Nested Loop as a fallback for join types or predicates not supported by Hash Join.

These measurements establish a reproducible performance baseline for future ASTRA-DB query execution optimizations.
