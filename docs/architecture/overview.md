# AstraDB Architecture Overview

## 1. Introduction

AstraDB is an experimental SQL database project implemented in Java. Its
codebase is organized as a multi-module Maven project, with separate
modules for shared foundations, SQL planning, query execution, storage,
transactions, and distributed-system components.

The architecture separates major database responsibilities so that they
can be developed and tested independently while communicating through
module APIs.

**Implementation status:** AstraDB is under active development. The
presence of a module or an interface does not, by itself, mean that a
complete production-ready distributed database workflow is implemented.
This page describes the current codebase structure and its architectural
boundaries, not a claim that every component is fully integrated.

## 2. High-Level Component View

The following diagram is a logical view of the main responsibilities. It
is intended to explain the boundaries between components; it is not a
runtime deployment diagram or a guarantee that every path is fully wired
end to end.

``` mermaid
flowchart TB
    Client["Client / CLI"]
    Node["AstraDB Node"]
    Coordinator["Query Coordinator"]
    SQL["SQL Planning<br/>Apache Calcite"]
    Executor["Query Executor<br/>Physical Operators"]
    Transaction["Transaction Manager"]
    Storage["Storage Engine<br/>RocksDB"]
    Metadata["Metadata"]
    Cluster["Cluster Management"]
    Raft["Raft Consensus"]
    Protocol["Protocol"]
    Common["Common Foundations"]

    Client --> Node
    Node --> Coordinator
    Coordinator --> SQL
    Coordinator --> Executor
    Executor --> Transaction
    Executor --> Storage
    Transaction --> Storage
    Transaction --> Metadata
    Cluster --> Raft
    Cluster --> Metadata
    Node --> Cluster
    Node --> Protocol

    Common -. shared types and utilities .-> Node
    Common -. shared types and utilities .-> SQL
    Common -. shared types and utilities .-> Executor
    Common -. shared types and utilities .-> Storage
    Common -. shared types and utilities .-> Transaction
    Common -. shared types and utilities .-> Raft
```

The diagram is deliberately high-level. The exact execution path depends
on the entry point and the functionality being exercised.

## 3. Main Architectural Areas

### 3.1 Application Entry Points

-   **`astra-node`** contains the server-node application and integrates
    several database modules. Its Maven configuration includes Spring
    Boot web, actuator, and validation dependencies.
-   **`astra-client`** contains client-facing functionality.
-   **`astra-cli`** contains command-line functionality.

These modules provide application-facing boundaries. Their existence
should not be interpreted as evidence that all client/server or
distributed workflows are production complete.

### 3.2 SQL Planning

-   **`astra-sql`** contains SQL-related planning contracts and
    integrates Apache Calcite.
-   It is separated from the physical query execution module.
-   Statistics and planning-related abstractions are part of this
    SQL/planning area.

This separation keeps SQL representation and planning concerns distinct
from the runtime implementation of physical operators.

### 3.3 Query Execution

-   **`astra-query-executor`** contains physical query execution
    functionality.
-   It depends on `astra-sql`, as well as storage, transaction,
    protocol, and common modules.
-   Physical operators execute the selected relational operations.
-   The current implementation includes Nested Loop Join and Hash Join
    operators.
-   Execution-side query optimization includes statistics
    collection/catalog functionality and join-strategy selection for the
    supported cases.

The optimizer's current capabilities are narrower than a fully mature
cost-based optimizer. Consult the query-optimization documentation for
the implemented scope and limitations.

### 3.4 Storage

-   **`astra-storage`** contains the storage engine and depends on
    `astra-common` and RocksDB JNI.
-   RocksDB provides the underlying embedded storage technology used by
    the project.
-   Storage abstractions are consumed by higher-level modules.

The storage module should be understood separately from transaction
semantics: persistence primitives and transaction visibility/lifecycle
are related, but they are not the same responsibility.

### 3.5 Transactions

-   **`astra-transaction`** contains transaction-management
    functionality.
-   Its Maven dependencies include storage, Raft, metadata, and common
    modules.
-   Transaction handling coordinates work that interacts with the
    storage layer.

See the transaction documentation for the lifecycle and MVCC behavior
that is actually implemented. Do not infer a particular isolation
guarantee solely from the existence of a transaction module.

### 3.6 Distributed-System Foundations

The codebase contains separate modules for:

-   **`astra-raft`** --- Raft consensus functionality.
-   **`astra-metadata`** --- metadata functionality.
-   **`astra-cluster`** --- cluster-management functionality.
-   **`astra-protocol`** --- protocol-related types and contracts.

These modules establish architectural foundations for distributed
coordination. Their presence does not imply that replication, sharding,
automatic failover, or distributed query execution is complete. Those
capabilities must be assessed individually against their implementation
and tests.

### 3.7 Shared Foundations

-   **`astra-common`** provides shared types and utilities used across
    modules.
-   The current source includes common exception and identity types, as
    well as clock and hybrid-timestamp abstractions.

Shared foundations help avoid duplicating cross-cutting primitives in
individual modules.

### 3.8 Testing and Performance

-   **`astra-testkit`** provides test-support functionality.
-   **`astra-benchmarks`** contains performance benchmarks. The
    repository includes JMH join-operator benchmarks and a benchmark
    report.

Benchmark results should be interpreted according to what the benchmark
measures. An operator-level benchmark is not automatically
representative of full SQL query latency or end-to-end database
throughput.

## 4. Module Dependency Boundaries

The parent `pom.xml` defines the Maven reactor and includes these
modules:

Module                      Primary responsibility
  --------------------------- ------------------------------------------
`astra-common`              Shared types and utilities
`astra-protocol`            Protocol-related contracts
`astra-sql`                 SQL planning and statistics abstractions
`astra-storage`             Storage engine
`astra-raft`                Raft consensus
`astra-metadata`            Metadata
`astra-cluster`             Cluster management
`astra-node`                Server-node application and integration
`astra-query-coordinator`   Query coordination
`astra-query-executor`      Physical query execution
`astra-transaction`         Transaction management
`astra-client`              Client-facing functionality
`astra-cli`                 Command-line functionality
`astra-testkit`             Test support
`astra-benchmarks`          Performance benchmarks

The Maven dependency graph is the authoritative source for compile-time
module dependencies. The table above summarizes responsibilities; it is
not a complete dependency graph.

## 5. Architectural Principles

The current module layout reflects several useful design boundaries:

1.  **Separate planning from execution.** SQL planning abstractions live
    separately from physical operators.
2.  **Separate storage from transaction management.** Persistence and
    transaction lifecycle/visibility are distinct concerns.
3.  **Keep shared primitives reusable.** Cross-cutting types and
    utilities belong in `astra-common` when appropriate.
4.  **Make distributed concerns explicit.** Consensus, metadata, cluster
    management, and protocol concerns have dedicated modules.
5.  **Test components independently.** Module-level tests and
    test-support utilities help validate behavior without requiring
    every test to run through the full node.
6.  **Measure performance deliberately.** Benchmarks should state
    whether they measure an operator, a query, or an end-to-end
    workflow.

## 6. Current Scope and Limitations

AstraDB is evolving. In particular:

-   The existence of Raft, cluster, metadata, and protocol modules
    should be treated as distributed-system foundations, not proof of a
    production-ready distributed SQL database.
-   Query optimization currently supports a defined subset of query
    shapes and join strategies; it is not a general-purpose optimizer
    for arbitrary plans.
-   Benchmark results need to be read in the context of the benchmark
    harness and measured operation.
-   Runtime integration and operational guarantees should be documented
    only after they are verified in code and tests.

For detailed behavior, continue with:

-   [Module Structure](module-structure.md)
-   [Data Flow](data-flow.md)
-   [SQL Processing](../sql/sql-processing.md)
-   [Physical Execution](../sql/physical-execution.md)
-   [Storage Engine](../storage/storage-engine.md)
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
-   [Query Optimization Overview](../query-optimization/overview.md)
-   [Raft Consensus](../distributed/raft-consensus.md)
