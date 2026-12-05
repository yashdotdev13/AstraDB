# Module Structure

AstraDB is organized as a multi-module Maven project. Each module has
its own `pom.xml`, while the root `pom.xml` acts as the parent project
and defines the Maven reactor.

This page explains the modules declared by the current parent POM, their
intended responsibility based on their artifact names and dependencies,
and their direct inter-module dependencies.

> **Source of truth:** The module list and dependency relationships
> below are taken from the repository's root and module POM files.
> Responsibilities are concise architectural descriptions; they should
> not be interpreted as a guarantee that every planned capability is
> fully implemented.

## 1. Maven Project Layout

The root `pom.xml` declares the following modules:

``` text
AstraDB/
├── pom.xml
├── astra-common/
├── astra-protocol/
├── astra-sql/
├── astra-storage/
├── astra-raft/
├── astra-metadata/
├── astra-cluster/
├── astra-node/
├── astra-query-coordinator/
├── astra-query-executor/
├── astra-transaction/
├── astra-client/
├── astra-cli/
├── astra-testkit/
└── astra-benchmarks/
```

The parent project uses:

-   Maven coordinates: `io.astradb:astra-db-parent`
-   Version: `0.1.0-SNAPSHOT`
-   Packaging: `pom`
-   Java release: `21`

The parent POM also manages versions for key dependencies, including
Spring Boot, gRPC, Protobuf, JUnit, RocksDB JNI, Apache Calcite, and
Testcontainers.

## 2. Module Responsibilities

### 2.1 `astra-common`

**Maven artifact:** `astra-common`

Provides shared types and utilities used by other modules.

The current source includes common exception and error-code types,
identity types such as node/request identifiers, and clock/timestamp
abstractions including hybrid logical clock-related types.

This module has no production dependency on another AstraDB module in
its POM. JUnit is declared for tests.

### 2.2 `astra-protocol`

**Maven artifact:** `astra-protocol`

Contains protocol-related contracts and communication dependencies.

Its POM depends on:

-   `astra-common`
-   gRPC Netty shaded transport
-   gRPC Protobuf
-   gRPC stub

The module provides a boundary for protocol-level types and gRPC-related
functionality.

### 2.3 `astra-sql`

**Maven artifact:** `astra-sql`

Contains SQL-engine planning abstractions and integrates Apache Calcite.

Its POM depends on:

-   `astra-common`
-   Apache Calcite Core

The SQL module is kept separate from the query executor. SQL/planning
contracts can therefore be used by execution components without putting
physical operator implementations into this module.

### 2.4 `astra-storage`

**Maven artifact:** `astra-storage`

Contains the storage-engine implementation.

Its POM depends on:

-   `astra-common`
-   RocksDB JNI

RocksDB JNI supplies the embedded RocksDB library used by the storage
module. The module also declares JUnit for tests.

### 2.5 `astra-raft`

**Maven artifact:** `astra-raft`

Contains Raft consensus functionality.

Its POM depends on:

-   `astra-common`
-   `astra-protocol`
-   `astra-storage`

The dependency on protocol provides access to communication-related
contracts, while storage is available to the Raft implementation. The
presence of this module alone does not establish that a complete
replicated database state machine or production failover workflow is
integrated.

### 2.6 `astra-metadata`

**Maven artifact:** `astra-metadata`

Contains metadata-related functionality.

Its POM depends on:

-   `astra-common`
-   `astra-storage`
-   `astra-raft`

This dependency set connects metadata functionality to shared
primitives, storage, and Raft-related components.

### 2.7 `astra-cluster`

**Maven artifact:** `astra-cluster`

Contains cluster-management functionality.

Its POM depends on:

-   `astra-common`
-   `astra-protocol`
-   `astra-raft`
-   `astra-metadata`

These dependencies establish module-level integration points for cluster
management, protocol communication, consensus, and metadata.

### 2.8 `astra-node`

**Maven artifact:** `astra-node`

Represents the AstraDB server-node application and integration module.

Its POM includes Spring Boot Web, Actuator, and Validation dependencies,
and depends on these AstraDB modules:

-   `astra-common`
-   `astra-storage`
-   `astra-raft`
-   `astra-protocol`
-   `astra-metadata`
-   `astra-cluster`
-   `astra-query-executor`
-   `astra-transaction`

The module is therefore an application-level integration point for
several database subsystems. Its POM also declares Spring Boot Test for
tests.

### 2.9 `astra-query-coordinator`

**Maven artifact:** `astra-query-coordinator`

Contains query-coordination functionality.

Its POM depends on:

-   `astra-common`
-   `astra-sql`
-   `astra-cluster`
-   `astra-protocol`
-   `astra-query-executor`

The dependency set places the coordinator between SQL planning,
execution, and cluster/protocol-related components.

### 2.10 `astra-query-executor`

**Maven artifact:** `astra-query-executor`

Contains physical query execution functionality.

Its POM depends on:

-   `astra-common`
-   `astra-sql`
-   `astra-storage`
-   `astra-protocol`
-   `astra-transaction`
-   Apache Calcite Core

The module also declares JUnit and Mockito for tests.

The current implementation includes physical join operators such as
Nested Loop Join and Hash Join. It also contains execution-side
statistics and join-strategy selection functionality for a limited set
of supported query shapes. See the query-optimization documentation for
the exact scope and limitations.

### 2.11 `astra-transaction`

**Maven artifact:** `astra-transaction`

Contains transaction-management functionality.

Its POM depends on:

-   `astra-common`
-   `astra-storage`
-   `astra-raft`
-   `astra-metadata`

This module connects transaction handling with storage and the project's
Raft/metadata foundations. The exact transaction lifecycle and
visibility guarantees should be described in the transaction-specific
documentation and verified against implementation and tests.

### 2.12 `astra-client`

**Maven artifact:** `astra-client`

Contains Java client-facing functionality.

Its POM depends on:

-   `astra-common`
-   `astra-protocol`

This module provides the client-side boundary over shared types and
protocol functionality.

### 2.13 `astra-cli`

**Maven artifact:** `astra-cli`

Contains command-line interface functionality.

Its POM depends on:

-   `astra-client`

The CLI is layered on the client module rather than directly declaring
dependencies on the storage or query-execution modules.

### 2.14 `astra-testkit`

**Maven artifact:** `astra-testkit`

Contains test-support functionality.

Its POM declares:

-   JUnit Jupiter
-   Testcontainers

The POM does not declare a direct dependency on another AstraDB module.
This keeps the test-support module's declared dependency surface
separate from the production modules.

### 2.15 `astra-benchmarks`

**Maven artifact:** `astra-benchmarks`

Contains performance benchmarks based on Java Microbenchmark Harness
(JMH).

Its POM depends on:

-   `astra-client`
-   `astra-query-executor`
-   JMH Core
-   JMH annotation processor

The module configures the Maven Shade Plugin to package a benchmark JAR
with the JMH main class. The repository currently includes join-operator
benchmark code and a benchmark report.

## 3. Direct Inter-Module Dependencies

The following table lists the direct AstraDB module dependencies
declared in each module's POM. It intentionally excludes third-party
libraries and test-scoped dependencies.

  -----------------------------------------------------------------------
Module                              Direct AstraDB module dependencies
  ----------------------------------- -----------------------------------
`astra-common`                      None

`astra-protocol`                    `astra-common`

`astra-sql`                         `astra-common`

`astra-storage`                     `astra-common`

`astra-raft`                        `astra-common`, `astra-protocol`,
`astra-storage`

`astra-metadata`                    `astra-common`, `astra-storage`,
`astra-raft`

`astra-cluster`                     `astra-common`, `astra-protocol`,
`astra-raft`, `astra-metadata`

`astra-node`                        `astra-common`, `astra-storage`,
`astra-raft`, `astra-protocol`,
`astra-metadata`, `astra-cluster`,
`astra-query-executor`,
`astra-transaction`

`astra-query-coordinator`           `astra-common`, `astra-sql`,
`astra-cluster`, `astra-protocol`,
`astra-query-executor`

`astra-query-executor`              `astra-common`, `astra-sql`,
`astra-storage`, `astra-protocol`,
`astra-transaction`

`astra-transaction`                 `astra-common`, `astra-storage`,
`astra-raft`, `astra-metadata`

`astra-client`                      `astra-common`, `astra-protocol`

`astra-cli`                         `astra-client`

`astra-testkit`                     None

`astra-benchmarks`                  `astra-client`,
`astra-query-executor`
  -----------------------------------------------------------------------

## 4. Simplified Dependency View

This diagram shows selected direct module dependencies. It is a
simplified view, not a complete rendering of every edge in the table
above.

``` mermaid
flowchart TD
    Common["astra-common"]
    Protocol["astra-protocol"]
    SQL["astra-sql"]
    Storage["astra-storage"]
    Raft["astra-raft"]
    Metadata["astra-metadata"]
    Cluster["astra-cluster"]
    Transaction["astra-transaction"]
    Executor["astra-query-executor"]
    Coordinator["astra-query-coordinator"]
    Node["astra-node"]
    Client["astra-client"]
    CLI["astra-cli"]
    Benchmarks["astra-benchmarks"]

    Protocol --> Common
    SQL --> Common
    Storage --> Common
    Raft --> Common
    Raft --> Protocol
    Raft --> Storage
    Metadata --> Common
    Metadata --> Storage
    Metadata --> Raft
    Cluster --> Common
    Cluster --> Protocol
    Cluster --> Raft
    Cluster --> Metadata
    Transaction --> Common
    Transaction --> Storage
    Transaction --> Raft
    Transaction --> Metadata
    Executor --> Common
    Executor --> SQL
    Executor --> Storage
    Executor --> Protocol
    Executor --> Transaction
    Coordinator --> Common
    Coordinator --> SQL
    Coordinator --> Cluster
    Coordinator --> Protocol
    Coordinator --> Executor
    Node --> Common
    Node --> Storage
    Node --> Raft
    Node --> Protocol
    Node --> Metadata
    Node --> Cluster
    Node --> Executor
    Node --> Transaction
    Client --> Common
    Client --> Protocol
    CLI --> Client
    Benchmarks --> Client
    Benchmarks --> Executor
```

In this diagram, an arrow points from a module to a module that it
depends on.

## 5. Why Keep These Boundaries?

The module layout provides several useful engineering boundaries:

-   **Shared foundations stay reusable:** common identifiers, errors,
    and time abstractions are not tied to a specific subsystem.
-   **SQL planning stays distinct from runtime execution:** planning
    abstractions and physical operators have separate module ownership.
-   **Storage and transaction management remain separate concerns:**
    storage provides persistence functionality, while transaction
    management coordinates transactional behavior.
-   **Distributed-system concerns have explicit modules:** protocol,
    Raft, metadata, and cluster management are not hidden inside the SQL
    executor.
-   **Application integration stays at the edge:** the node module
    depends on lower-level subsystems to assemble the server
    application.
-   **Client and CLI are layered:** the CLI depends on the client module
    rather than directly on internal execution or storage modules.
-   **Benchmarks are isolated:** performance experiments do not need to
    become part of the production module structure.

## 6. Dependency Rules for New Development

When adding a feature or module:

1.  Put a type or abstraction in the lowest-level module that genuinely
    owns it.
2.  Avoid adding dependencies from foundational modules to
    application-level modules.
3.  Keep SQL planning contracts separate from physical execution
    implementations.
4.  Avoid introducing circular Maven dependencies.
5.  Add only the module dependencies required by the implementation.
6.  Use the root POM as the source of truth for reactor membership and
    shared dependency versions.
7.  Update this document when module responsibilities or direct
    dependencies change.

## 7. Related Documentation

-   [Architecture Overview](overview.md)
-   [Data Flow](data-flow.md)
-   [SQL Processing](../sql/sql-processing.md)
-   [Logical Planning](../sql/logical-planning.md)
-   [Physical Execution](../sql/physical-execution.md)
-   [Storage Engine](../storage/storage-engine.md)
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
