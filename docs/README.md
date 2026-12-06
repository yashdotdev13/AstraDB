# AstraDB Documentation

Welcome to the AstraDB documentation. This documentation describes the
project's architecture, development workflow, SQL engine, storage and
transaction model, query optimization, distributed-system components,
benchmarks, and development roadmap.

AstraDB is an evolving Java database project. Some pages describe
implemented components, while others explicitly document incomplete
areas and proposed designs. Read implementation-status notes carefully;
a documented design is not necessarily a shipped capability.

## Documentation map

### Getting started

  ----------------------------------------------------------------------------------------
Document                                             Description
  ---------------------------------------------------- -----------------------------------
[Quick Start](getting-started/quick-start.md)  Clone, build, start AstraDB, execute SQL, and verify
                                                   persistence
[Prerequisites](getting-started/prerequisites.md)    Required tools and environment
setup

[Build and Test](getting-started/build-and-test.md)  Build the Maven project and run
tests

[Local                                               Clone, configure, modify, and
Development](getting-started/local-development.md)   verify the project locally
  ----------------------------------------------------------------------------------------

### Architecture

  ----------------------------------------------------------------------------------
Document                                       Description
  ---------------------------------------------- -----------------------------------
[Architecture                                  High-level system architecture and
Overview](architecture/overview.md)            component responsibilities

[Module                                        Maven modules, responsibilities,
Structure](architecture/module-structure.md)   and dependency relationships

[Data Flow](architecture/data-flow.md)         Conceptual request and data flow
across the system
  ----------------------------------------------------------------------------------

### Storage

  ------------------------------------------------------------------------
Document                             Description
  ------------------------------------ -----------------------------------
[Storage                             Persistent storage, RocksDB
Engine](storage/storage-engine.md)   integration, and storage behavior

[Write-Ahead                         WAL records, append flow,
Log](storage/write-ahead-log.md)     durability, recovery, and
checkpoints
  ------------------------------------------------------------------------

### Transactions

  ---------------------------------------------------------------------------------------
Document                                            Description
  --------------------------------------------------- -----------------------------------
[Transaction                                        Transaction states, commit,
Lifecycle](transactions/transaction-lifecycle.md)   rollback, and lifecycle behavior

[MVCC](transactions/mvcc.md)                        Version chains, snapshots,
visibility, and current isolation
boundaries
  ---------------------------------------------------------------------------------------

### SQL engine

  ---------------------------------------------------------------------------
Document                                Description
  --------------------------------------- -----------------------------------
[SQL Processing](sql/sql-processing.md) SQL parsing, validation, planning,
and execution flow

[SQL API](sql/sql-api.md)                       REST endpoint, request/response formats,
                                                SQL examples, and runtime limitations

[CRUD SQL Examples](../examples/sql/basic-crud.sql)  Runnable INSERT, SELECT,
                                                    UPDATE, and DELETE examples
[Logical                                Calcite relational plans and
Planning](sql/logical-planning.md)      logical optimization

[Physical                               Physical operators, plan
Execution](sql/physical-execution.md)   translation, joins, and result
execution
  ---------------------------------------------------------------------------

### Query optimization

  -----------------------------------------------------------------------------------------------
Document                                                    Description
  ----------------------------------------------------------- -----------------------------------
[Optimization Overview](query-optimization/overview.md)     Overview of optimizer components
and their current integration

[Statistics](query-optimization/statistics.md)              Table and column statistics
collection and catalog

[Cardinality                                                Predicate and join cardinality
Estimation](query-optimization/cardinality-estimation.md)   estimates

[Cost Model](query-optimization/cost-model.md)              CPU/memory cost estimates and join
strategy selection
  -----------------------------------------------------------------------------------------------

### Distributed systems

  -------------------------------------------------------------------------------
Document                                    Description
  ------------------------------------------- -----------------------------------
[Raft                                       Roles, elections, log replication,
Consensus](distributed/raft-consensus.md)   commit tracking, and snapshots

[Replication](distributed/replication.md)   Leader-to-follower replication,
catch-up, and failure handling

[Sharding](distributed/sharding.md)         Current sharding status and
proposed future architecture
  -------------------------------------------------------------------------------

### Benchmarks

  --------------------------------------------------------------------------------
Document                                     Description
  -------------------------------------------- -----------------------------------
[JOIN                                        JMH methodology and Hash Join vs
Benchmarks](benchmarks/join-benchmarks.md)   Nested Loop Join results

  --------------------------------------------------------------------------------

### Development

  -----------------------------------------------------------------------
Document                            Description
  ----------------------------------- -----------------------------------
[Development                        Current baseline, engineering
Roadmap](development/roadmap.md)    priorities, and future milestones

  -----------------------------------------------------------------------

## Suggested reading paths

### New contributors

1.  [Prerequisites](getting-started/prerequisites.md)
2.  [Build and Test](getting-started/build-and-test.md)
3.  [Local Development](getting-started/local-development.md)
4.  [Architecture Overview](architecture/overview.md)
5.  [Module Structure](architecture/module-structure.md)

### Understanding query execution

1.  [SQL Processing](sql/sql-processing.md)
2.  [Logical Planning](sql/logical-planning.md)
3.  [Physical Execution](sql/physical-execution.md)
4.  [Optimization Overview](query-optimization/overview.md)
5.  [Cardinality
    Estimation](query-optimization/cardinality-estimation.md)
6.  [Cost Model](query-optimization/cost-model.md)
7.  [JOIN Benchmarks](benchmarks/join-benchmarks.md)

### Understanding persistence and transactions

1.  [Storage Engine](storage/storage-engine.md)
2.  [Write-Ahead Log](storage/write-ahead-log.md)
3.  [Transaction Lifecycle](transactions/transaction-lifecycle.md)
4.  [MVCC](transactions/mvcc.md)

### Understanding distributed components

1.  [Architecture Overview](architecture/overview.md)
2.  [Raft Consensus](distributed/raft-consensus.md)
3.  [Replication](distributed/replication.md)
4.  [Sharding](distributed/sharding.md)
5.  [Development Roadmap](development/roadmap.md)

## Documentation conventions

-   **Implemented:** The behavior is represented in the inspected source
    code. Its integration and production readiness must still be
    evaluated separately.
-   **Partial or limited:** An implementation exists, but only for a
    documented subset of cases.
-   **Proposed / future work:** The page describes a design direction or
    roadmap item, not an existing capability.
-   **Not found:** The inspected repository baseline did not contain the
    described implementation.

Code paths, module boundaries, and behavior can change as the project
evolves. When updating a page, verify statements against the current
source and tests.

## Contributing to the documentation

When changing implementation: 1. Update the relevant architecture or
component page. 2. Distinguish new behavior from planned behavior. 3.
Include relevant source paths and tests. 4. Document limitations and
failure behavior. 5. Update this index when adding, removing, or
renaming a page.

For repository setup and contribution workflow, see [Local
Development](getting-started/local-development.md).

------------------------------------------------------------------------

AstraDB is under active development. Documentation should be treated as
a description of the stated repository baseline, not as a guarantee of
production readiness.
