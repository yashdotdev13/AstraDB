# AstraDB

[![Java
21](https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Maven](https://img.shields.io/badge/Build-Maven-C71A36?logo=apachemaven&logoColor=white)](https://maven.apache.org/)
[![Apache
Calcite](https://img.shields.io/badge/SQL_Planning-Apache_Calcite-2E6E9E)](https://calcite.apache.org/)
[![RocksDB](https://img.shields.io/badge/Storage-RocksDB-4B6F9C)](https://rocksdb.org/)
[![Project
Status](https://img.shields.io/badge/Project-In_Development-yellow)](#)

AstraDB is an evolving distributed SQL database project built in Java.
It brings together database components for SQL processing, query
execution, transactional storage, and distributed coordination. The
project is under active development, and individual components have
different levels of implementation and integration.

## Core Components

-   **SQL Engine** --- SQL parsing, validation, relational planning, and
    logical optimization using Apache Calcite.
-   **Query Executor** --- Physical relational operators, including
    scan, filter, projection, aggregation, sorting, and join execution.
-   **Storage Engine** --- Persistent storage backed by RocksDB, with
    write-ahead logging and MVCC-oriented version management.
-   **Transaction Manager** --- Transaction lifecycle, snapshot
    visibility, commit, and rollback coordination.
-   **Query Optimization** --- Table and column statistics, cardinality
    estimation, a CPU/memory cost model, and join strategy selection.
-   **Raft Consensus** --- Consensus primitives for leader election, log
    replication, commit tracking, and snapshots.
-   **Cluster and Metadata** --- Module foundations for cluster
    management and database metadata; complete cluster management and
    sharding remain areas of ongoing development.

## Architecture

AstraDB is organized as a multi-module Maven project. The modules
separate shared types and protocols from SQL processing, storage,
consensus, query coordination, execution, transactions, client tooling,
testing, and benchmarks.

For a deeper explanation, see the [Architecture
Overview](docs/architecture/overview.md) and [Module
Structure](docs/architecture/module-structure.md).

## Build and Test

The project includes a Maven Wrapper. From the repository root, use:

``` bash
# Build all modules and run verification
./mvnw clean verify
```

On Windows PowerShell:

``` powershell
.\mvnw.cmd clean verify
```

To build with a locally installed Maven instead:

``` bash
mvn clean verify
```

See [Build and Test](docs/getting-started/build-and-test.md) for focused
module builds and test commands.

## Documentation

The full documentation index is available at
**[docs/README.md](docs/README.md)**.

Key topics:
-   [Quick Start](docs/getting-started/quick-start.md)
-   [Getting Started](docs/getting-started/prerequisites.md)
-   [Architecture](docs/architecture/overview.md)
-   [Storage Engine](docs/storage/storage-engine.md)
-   [Write-Ahead Log](docs/storage/write-ahead-log.md)
-   [Transactions and MVCC](docs/transactions/transaction-lifecycle.md)
-   [SQL Processing](docs/sql/sql-processing.md)
-   [SQL API](docs/sql/sql-api.md)
-   [Logical Planning](docs/sql/logical-planning.md)
-   [Physical Execution](docs/sql/physical-execution.md)
-   [Query Optimization](docs/query-optimization/overview.md)
-   [Raft Consensus](docs/distributed/raft-consensus.md)
-   [Replication](docs/distributed/replication.md)
-   [Sharding Design and Status](docs/distributed/sharding.md)
-   [JOIN Benchmarks](docs/benchmarks/join-benchmarks.md)
-   [Development Roadmap](docs/development/roadmap.md)

## Benchmarks

The repository includes JOIN operator benchmarks comparing Hash Join and
Nested Loop Join under several data distributions and input sizes. See
the [JOIN Benchmark Report](docs/benchmarks/join-benchmarks.md) for
methodology, results, and reproduction instructions.

Benchmark results describe the tested operator workloads; they should
not be interpreted as end-to-end SQL throughput or production
performance guarantees.

## Project Status

AstraDB is a work in progress. SQL planning, physical execution,
transactional storage, MVCC, and Raft-related components are represented
in the codebase, but their integration and operational completeness
vary. Full cluster management, production-grade distributed SQL
execution, and sharding should not be assumed to be complete.

Consult the [Development Roadmap](docs/development/roadmap.md) for the
current engineering priorities and planned work. Implementation details
and interfaces may change as development progresses.
