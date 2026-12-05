# AstraDB Development Roadmap

This roadmap is an engineering planning document for AstraDB. It
separates capabilities already represented in the repository from
proposed work. It is not a release schedule or a claim that every listed
capability is production-ready.

**Project status:** AstraDB is under active development. The repository
README describes it as a distributed SQL database built in Java,
combining SQL planning and execution, transactional storage,
replication, and distributed coordination.

## 1. Roadmap principles

Development should prioritize correctness and integration before adding
more distributed features.

1.  Preserve clear module boundaries.
2.  Make transaction and recovery behavior testable.
3.  Integrate implemented components through end-to-end tests.
4.  Measure performance with reproducible benchmarks.
5.  Clearly document unsupported SQL and distributed semantics.
6.  Avoid describing a component as production-ready solely because its
    isolated tests pass.

## 2. Current repository baseline

The root Maven project currently targets Java 21 and contains these
modules:

  -----------------------------------------------------------------------
Module                              Responsibility indicated by module
name and project architecture
  ----------------------------------- -----------------------------------
`astra-common`                      Shared primitives and utilities

`astra-protocol`                    Protocol types and contracts

`astra-sql`                         SQL parsing, validation, planning,
and optimization contracts

`astra-storage`                     Persistent storage and MVCC

`astra-raft`                        Raft consensus primitives

`astra-metadata`                    Metadata module foundation

`astra-cluster`                     Cluster management module
foundation

`astra-node`                        Node application and Raft HTTP
transport

`astra-query-coordinator`           Query coordination

`astra-query-executor`              Physical operators and query
execution

`astra-transaction`                 Transaction management

`astra-client`                      Client-facing integration

`astra-cli`                         Command-line interface

`astra-testkit`                     Shared test support

`astra-benchmarks`                  JMH benchmarks
-----------------------------------------------------------------------

The following capabilities have implementation and documentation in the
current project baseline:

-   SQL parsing, validation, logical planning, and a set of physical
    operators.
-   Nested Loop and Hash Join operators.
-   Logical optimization rules and statistics/cardinality/cost
    estimation components.
-   RocksDB-backed storage, MVCC version chains, and WAL-related
    persistence/recovery components.
-   Local transaction lifecycle and snapshot-based visibility.
-   Raft election, log replication, commit tracking, snapshot-related
    components, and HTTP transport.
-   JMH benchmarks comparing Hash Join and Nested Loop Join.

These statements describe components present in the codebase, not a
guarantee that all features are integrated into a complete distributed
SQL product.

### Known integration and scope boundaries

The existing implementation notes identify several important gaps:

-   The SQL coordinator's SELECT path does not explicitly invoke the
    logical optimizer.
-   Current cost-based join selection has a narrow supported scope:
    INNER, single-column equi-joins, direct table-scan inputs, and
    available statistics.
-   Statistics are held in an in-memory catalog and are not
    automatically refreshed by DML.
-   The current transaction implementation does not provide cross-shard
    atomicity.
-   The current repository does not contain a complete shard map, shard
    routing, distributed query fan-out, or shard rebalancing
    implementation.
-   The presence of Raft components does not mean every SQL/storage
    mutation is already replicated through Raft.

Treat these as concrete engineering constraints when planning subsequent
work.

## 3. Priority roadmap

The phases below are a suggested order of work. They are not assigned
release dates.

### Phase 1 --- Stabilize core correctness

**Goal:** Establish a reliable single-node SQL and transactional storage
baseline.

Work items: - Maintain a repeatable full Maven build and test suite. -
Expand SQL parser, validator, planner, and executor integration tests. -
Test transaction commit, rollback, read-your-writes, and snapshot
visibility under concurrent access. - Test WAL recovery across partial
writes, restart, and checkpoint boundaries. - Verify RocksDB batch
atomicity and recovery behavior. - Document unsupported SQL constructs
and transaction isolation guarantees.

**Completion criteria:** - Core tests are deterministic and
repeatable. - Recovery tests demonstrate the expected durable state
after restart. - SQL execution behavior and unsupported cases are
documented. - Transaction guarantees are explicit rather than inferred
from implementation details.

### Phase 2 --- Complete SQL planning and execution integration

**Goal:** Make the SQL planning and execution pipeline predictable and
observable.

Work items: - Define the intended optimizer invocation point and
integrate it into the SELECT path where appropriate. - Add plan-level
tests that verify logical optimization results. - Expand physical
translation coverage and reject unsupported plan shapes explicitly. -
Clarify SQL result materialization and resource ownership. - Add
end-to-end tests for SELECT, INSERT, UPDATE, and DELETE. - Define and
test supported JOIN types, predicates, expressions, and aggregate
behavior. - Decide and document the intended MERGE support boundary.

**Completion criteria:** - Tests cover SQL from parsing through physical
execution. - Explainable logical and physical plans are available for
debugging. - Unsupported operations fail with clear errors. -
Transaction ownership remains explicit: the caller controls commit and
rollback where that is the current contract.

### Phase 3 --- Improve statistics and cost-based optimization

**Goal:** Make optimizer decisions more accurate and measurable.

Work items: - Define an explicit statistics refresh workflow and safe
transaction-consistency requirements. - Consider persistence of
statistics across restart. - Add histograms or richer distribution
summaries for skewed data. - Improve range and compound-predicate
estimates. - Evaluate join cardinality estimates against generated
datasets. - Revisit CPU and memory cost units and calibrate them using
measured operator behavior. - Evaluate both hash build-side choices
rather than always building the right input. - Expand cost-based
selection beyond the currently narrow translator scope only when
correctness and tests support it.

**Completion criteria:** - Estimation tests compare predicted and actual
cardinalities across representative distributions. - Stale-statistics
behavior is documented. - Cost decisions are explainable and tested. -
Benchmark evidence supports changes to join strategy selection.

### Phase 4 --- Strengthen performance and benchmark coverage

**Goal:** Build a reliable performance baseline for query operators and
the SQL engine.

Work items: - Preserve the existing JMH Hash Join vs Nested Loop
baseline. - Add skewed-key and high-output-cardinality scenarios. -
Benchmark different key types and row widths. - Measure memory
allocation and GC behavior consistently. - Add benchmarks for scans,
filters, projections, sorting, aggregation, and end-to-end query
execution. - Separate operator microbenchmarks from full SQL/database
benchmarks. - Record JDK, hardware, heap settings, benchmark parameters,
and source revision with every published result.

**Completion criteria:** - Performance claims are reproducible. -
Benchmarks cover both typical and pathological distributions. - No
optimization is accepted solely on one microbenchmark result.

### Phase 5 --- Complete distributed metadata and cluster management

**Goal:** Build the foundations needed to operate multiple database
nodes coherently.

Work items: - Define stable node identity and cluster membership
metadata. - Design a consistent metadata catalog and its
persistence/recovery strategy. - Define cluster membership changes and
failure detection semantics. - Define how node metadata and consensus
state interact. - Add integration tests for node restart, network
partition, stale metadata, and membership changes. - Specify which
operations are protected by Raft and which are not.

**Completion criteria:** - Cluster membership has a defined source of
truth. - Metadata recovery is tested. - Consensus guarantees and
limitations are explicit. - The system does not imply data replication
for operations that are not actually routed through the replicated log.

### Phase 6 --- Integrate replicated data operations

**Goal:** Connect consensus and storage with a clearly defined
replicated state machine.

Work items: - Define the replicated command format for data mutations. -
Specify the exact point at which a committed log entry is applied to
storage. - Ensure state-machine application is deterministic and
idempotent or safely recoverable. - Test leader changes during writes. -
Test follower restart and log catch-up. - Test snapshot creation,
installation, and recovery with real database state. - Verify that
client success responses align with the documented durability and quorum
guarantees.

**Completion criteria:** - Replicated writes have explicit commit and
acknowledgement semantics. - Failover tests verify that committed data
remains available. - Snapshot recovery restores the intended application
state. - Tests cover failures between log commit and state-machine
application.

### Phase 7 --- Design and implement sharding

**Goal:** Distribute different subsets of data across independently
replicated shard groups.

This is future work; the inspected repository baseline does not contain
a complete sharding implementation.

Work items: - Define shard IDs, shard keys, partition strategies, and
ownership metadata. - Implement a consistent shard catalog. - Implement
deterministic key-to-shard routing. - Define one Raft group per shard,
if that is the selected replication model. - Add single-shard query
routing. - Add multi-shard execution and partial-result merging. -
Define cross-shard transaction semantics before implementing multi-shard
writes. - Design safe shard movement, splitting, and rebalancing. - Test
stale routing metadata and interrupted migrations.

**Completion criteria:** - Shard ownership is authoritative and
recoverable. - Requests route to the correct shard. - Replication is
scoped to the correct shard group. - Multi-shard query and transaction
semantics are documented and tested. - Rebalancing does not lose or
expose conflicting writes.

### Phase 8 --- Operational readiness

**Goal:** Make the database diagnosable and safer to operate.

Potential work items: - Expose health, readiness, and node/cluster
status. - Add metrics for query latency, operator rows, storage latency,
WAL activity, transaction outcomes, and Raft state. - Add structured
logs and trace correlation across query and storage layers. - Define
configuration validation and safe defaults. - Document backup, restore,
upgrade, and recovery procedures. - Add load, soak, and fault-injection
tests. - Define security requirements for client and inter-node
communication.

**Completion criteria:** - Operators can identify node, storage, query,
and replication health. - Recovery and backup procedures are tested. -
Failure modes produce actionable diagnostics. - Operational behavior is
documented.

## 4. Suggested immediate next steps

Given the current implementation baseline, a sensible near-term sequence
is:

1.  Review and close correctness gaps in the SQL-to-physical-execution
    path.
2.  Add end-to-end tests for transaction-backed SQL DML and SELECT
    behavior.
3.  Decide how and when logical optimization is invoked by the SQL
    coordinator.
4.  Improve statistics lifecycle and test cardinality estimates against
    actual results.
5.  Expand JMH coverage beyond the existing join comparison.
6.  Define the contract between Raft commit and storage state-machine
    application before claiming replicated SQL writes.
7.  Start cluster metadata and sharding design only after the
    replication integration boundary is clear.

This ordering reduces the risk of building distributed routing on top of
incomplete local execution or unclear durability semantics.

## 5. Definition of done for roadmap items

A feature should not be considered complete merely because its main
class exists. For each roadmap item, require:

-   A documented contract and explicit non-goals.
-   Unit tests for normal and edge cases.
-   Integration tests at the relevant module boundary.
-   Failure/recovery tests where persistence or distribution is
    involved.
-   Observability sufficient to diagnose failures.
-   Updated architecture and user documentation.
-   A successful relevant Maven verification.
-   Benchmarks when the change makes a performance claim.

## 6. How to maintain this roadmap

Update this document when implementation status changes.

For each work item: 1. Link the relevant issue or pull request. 2.
Record the implementation branch or commit when useful. 3. Move an item
to completed only after its completion criteria are met. 4. Keep
partially implemented work clearly marked. 5. Record deferred work and
the reason for deferral.

Avoid adding estimated dates until scope, dependencies, and available
engineering capacity are known.

## 7. Related documentation

-   [Architecture Overview](../architecture/overview.md)
-   [Module Structure](../architecture/module-structure.md)
-   [SQL Processing](../sql/sql-processing.md)
-   [Physical Execution](../sql/physical-execution.md)
-   [Query Optimization Overview](../query-optimization/overview.md)
-   [Storage Engine](../storage/storage-engine.md)
-   [Write-Ahead Log](../storage/write-ahead-log.md)
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
-   [MVCC](../transactions/mvcc.md)
-   [Raft Consensus](../distributed/raft-consensus.md)
-   [Replication](../distributed/replication.md)
-   [Sharding](../distributed/sharding.md)
-   [JOIN Benchmarks](../benchmarks/join-benchmarks.md)
