# Sharding

This document records the current sharding status of AstraDB and
explains the concepts and implementation boundaries that should guide
future work.

**Current status:** The inspected `main` branch does not contain a
sharding implementation. There are no Java source files or tests for
shard assignment, partition maps, key routing, rebalancing, or
distributed query execution under sharding. The `astra-cluster` and
`astra-metadata` modules currently contain Maven module descriptors, but
no source implementation was found in those modules.

The concepts below are therefore an architectural guide, not a
description of working AstraDB behavior.

## 1. What sharding means

Sharding is horizontal partitioning: a logical dataset is divided into
smaller partitions called shards, and different nodes own different
shards.

For example, a logical `users` table might be split into ranges:

Shard     User ID range          Owning node
  --------- ---------------------- -------------
Shard A   1--1,000,000           Node 1
Shard B   1,000,001--2,000,000   Node 2
Shard C   2,000,001--3,000,000   Node 3

This is only an illustrative range-partitioning example. AstraDB does
not currently implement this mapping.

The purpose of sharding is to distribute data and workload across
multiple machines. It is different from replication:

-   **Sharding** distributes different subsets of data across nodes.
-   **Replication** keeps copies of the same shard data on multiple
    nodes for availability and fault tolerance.

A distributed database can combine both: each shard has a leader and one
or more replicas.

## 2. Sharding versus replication in AstraDB

AstraDB already contains Raft protocol components for leader election,
replicated log handling, commit tracking, and snapshots. Those
components are not themselves a sharding system.

A useful future architecture could look like this:

``` mermaid
flowchart TB
    C["SQL Client"] --> Q["Query Coordinator"]
    Q --> M["Cluster Metadata / Shard Map"]
    M --> S1["Shard A"]
    M --> S2["Shard B"]
    M --> S3["Shard C"]
    subgraph A["Shard A replica group"]
      S1 --> R1["Raft Leader + Followers"]
    end
    subgraph B["Shard B replica group"]
      S2 --> R2["Raft Leader + Followers"]
    end
    subgraph C["Shard C replica group"]
      S3 --> R3["Raft Leader + Followers"]
    end
```

This diagram is a proposed conceptual model only. The current repository
does not yet connect SQL routing, shard ownership, and independent Raft
groups in this way.

## 3. Shard key

A shard key is the column or set of columns used to determine which
shard owns a row.

A good shard key should: - Distribute writes and storage reasonably
evenly. - Avoid concentrating most requests on one shard. - Be available
when routing common queries. - Minimize cross-shard operations where
possible. - Remain stable enough that rows do not need frequent
relocation.

Examples of possible keys include: - `customer_id` - `tenant_id` - A
composite key such as `(tenant_id, account_id)`

These are general design examples, not supported AstraDB configuration
options.

### Key selection trade-offs

A monotonically increasing key can create a hot range if new records
always route to the same range shard. A low-cardinality key can produce
uneven shard sizes. A tenant-based key can make tenant-scoped queries
efficient, but a very large tenant can become a hot shard.

Shard-key selection is therefore a workload and data-model decision, not
merely a hashing implementation detail.

## 4. Common partitioning strategies

The following strategies are candidates for a future AstraDB design.

### 4.1 Range partitioning

A key range maps to a shard.

``` text
1       - 1,000,000  -> Shard A
1,000,001 - 2,000,000 -> Shard B
2,000,001 - 3,000,000 -> Shard C
```

Advantages: - Efficient range scans when the range key matches the
query. - Natural ordering of key ranges.

Trade-offs: - Hotspot risk for sequential keys. - Splitting and moving
ranges requires metadata and data-transfer coordination.

### 4.2 Hash partitioning

A hash function maps a shard key to a partition:

\[ `\text{shard}`{=tex} = hash(`\text{shardKey}`{=tex}) `\bmod `{=tex}N
\]

Advantages: - Often distributes uniformly when the hash and key
distribution are suitable. - Simple routing for equality lookups.

Trade-offs: - Range queries may need to contact many shards. - Changing
(N) can remap many keys.

### 4.3 Consistent hashing

Consistent hashing maps nodes and keys onto a logical ring. When
membership changes, the design aims to limit how many keys need
reassignment.

Virtual nodes can improve balance.

Trade-offs include ring metadata, membership coordination, and data
movement. No consistent-hashing implementation was found in the
inspected AstraDB source.

## 5. Metadata required by a sharded database

A sharded database needs authoritative metadata describing where data
lives.

A future shard catalog would likely need concepts such as:

  -----------------------------------------------------------------------
Metadata                            Purpose
  ----------------------------------- -----------------------------------
Shard ID                            Stable identity for a shard

Key range or partition token        Identifies the data owned by the
shard

Replica set                         Nodes holding copies of that shard

Leader identity                     Current Raft leader for the shard

Assignment epoch/version            Detects stale routing information

Lifecycle state                     Tracks creation, movement, split,
or retirement
  -----------------------------------------------------------------------

The catalog must have a consistency and recovery strategy. Nodes should
not independently invent ownership decisions.

The `astra-metadata` module currently has dependencies on
`astra-common`, `astra-storage`, and `astra-raft`, but the inspected
module POM does not establish that a shard catalog or routing metadata
is implemented.

## 6. Query routing

A query coordinator in a sharded database must determine which shard or
shards contain the rows needed by a query.

A possible routing flow:

``` mermaid
flowchart TD
    A["Receive SQL query"] --> B["Parse and plan query"]
    B --> C["Extract shard-key constraints"]
    C --> D["Consult shard map"]
    D --> E{"Can target one shard?"}
    E -->|Yes| F["Route to owning shard"]
    E -->|No| G["Fan out to relevant shards"]
    F --> H["Execute and return result"]
    G --> I["Merge partial results"]
    I --> H
```

This is a proposed flow. The current SQL execution path documented in
`sql/` does not include shard-map lookup or distributed fan-out.

### Single-shard queries

A query containing an equality predicate on the shard key can often be
routed to one shard.

Example:

``` sql
SELECT *
FROM orders
WHERE customer_id = 42;
```

If `customer_id` were the shard key, the coordinator could identify one
target shard.

### Multi-shard queries

Queries without sufficient shard-key constraints may need to run on
several shards.

Examples: - Aggregations across all customers. - Queries filtering only
on a non-shard-key column. - Global ordering or reporting queries.

The coordinator would need to combine partial results correctly.
Aggregates such as `COUNT`, `SUM`, `MIN`, and `MAX` can often be
decomposed, while `AVG` requires combining sum and count rather than
averaging shard averages. Global `ORDER BY` and `LIMIT` need coordinated
merge behavior.

These capabilities are not currently established by the repository's SQL
executor.

## 7. Replication within each shard

A common architecture is to assign a separate Raft group to each shard.

For example:

``` text
Shard A: Node 1 (leader), Node 2 (follower), Node 3 (follower)
Shard B: Node 2 (leader), Node 3 (follower), Node 4 (follower)
Shard C: Node 3 (leader), Node 4 (follower), Node 1 (follower)
```

This distributes leadership and allows each shard to make progress
independently, subject to its own quorum.

AstraDB has Raft consensus and replication components, but the inspected
code does not show a shard-aware Raft group registry, per-shard log
ownership, or a mapping from a shard ID to a Raft group. Do not assume
the existing three-node Raft integration test demonstrates multi-shard
replication.

## 8. Rebalancing and resharding

As data grows or node capacity changes, a sharded database may need to
move data between nodes.

A safe migration design generally needs to: 1. Select the shard or key
range to move. 2. Record the current ownership version. 3. Copy a
consistent initial snapshot to the destination. 4. Capture writes that
occur while copying. 5. Replay or synchronize those writes. 6.
Coordinate a cutover so only the new owner accepts writes. 7. Publish
the new ownership version. 8. Retire the old copy only after the
transition is safe.

A production design must also handle failures during every stage,
including retries and rollback.

No shard migration, range splitting, ownership epoch, or rebalancing
implementation was found in the inspected repository.

## 9. Cross-shard transactions

A transaction that touches multiple shards introduces a distributed
atomicity problem.

For example:

``` sql
UPDATE accounts SET balance = balance - 100 WHERE account_id = 10;
UPDATE accounts SET balance = balance + 100 WHERE account_id = 20;
```

If the two accounts are on different shards, both updates must commit or
neither should become visible.

A possible solution is a distributed transaction protocol such as
two-phase commit, often combined with a coordinator and durable
transaction state. Other systems choose weaker semantics or
application-level workflows.

AstraDB's current transaction and MVCC documentation describes local
transaction behavior. The inspected source does not establish a
cross-shard transaction coordinator or distributed atomic commit. Raft
consensus within a replica group does not automatically provide
atomicity across multiple shard groups.

## 10. Implementation status in the repository

The following table separates what was found from what remains future
work.

  -----------------------------------------------------------------------
Capability                          Current repository evidence
  ----------------------------------- -----------------------------------
Raft leader election and log        Implemented protocol components in
replication                         `astra-raft`

HTTP transport for Raft RPCs        Implemented in `astra-node`

Cluster management module           Maven module descriptor exists; no
Java implementation found

Metadata module                     Maven module descriptor exists; no
Java implementation found

Shard catalog / shard map           Not found

Shard-key definition and partition  Not found
strategy

SQL-to-shard routing                Not found

Distributed query fan-out and       Not found
result merge

Per-shard Raft group management     Not found

Shard migration / split /           Not found
rebalancing

Cross-shard transactions            Not found
-----------------------------------------------------------------------

This status reflects the inspected `main` branch at the time this
document was prepared. Re-check the source tree before treating it as
the current state after future development.

## 11. Suggested implementation sequence

A practical order for implementing sharding would be:

1.  **Define shard metadata types** --- shard identity, partition
    boundaries, replica membership, leader, and ownership epoch.
2.  **Implement a shard catalog** --- persistent and consistently
    updated metadata.
3.  **Implement partition strategies** --- start with hash or range
    partitioning and deterministic key routing.
4.  **Introduce a shard-aware Raft group abstraction** --- one
    independent consensus group per shard.
5.  **Add routing to the query coordinator** --- route single-shard
    operations and identify multi-shard operations.
6.  **Add distributed execution** --- remote requests, partial results,
    and result merging.
7.  **Define transaction semantics** --- explicitly decide whether
    cross-shard transactions are supported and how atomicity is
    achieved.
8.  **Implement migration and rebalancing** --- consistent copying,
    write catch-up, ownership cutover, and failure recovery.
9.  **Add integration and failure tests** --- node loss, stale metadata,
    split/merge, migration interruption, and cross-shard query
    correctness.

This is a proposed roadmap, not a statement that these features are
already present.

## 12. Source code locations checked

The repository tree and module descriptors were inspected for
sharding-related implementation.

``` text
astra-cluster/
└── pom.xml

astra-metadata/
└── pom.xml

astra-node/src/main/java/io/astradb/node/
├── RaftStatusController.java
├── RaftStatusResponse.java
├── config/
└── transport/
```

The source-tree search did not find Java files with shard, partition, or
sharding-related names. The `astra-cluster` and `astra-metadata` POMs
declare module dependencies, but dependencies alone do not prove runtime
functionality.

## 13. Related documentation

-   [Raft Consensus](raft-consensus.md)
-   [Replication](replication.md)
-   [Module Structure](../architecture/module-structure.md)
-   [Data Flow](../architecture/data-flow.md)
-   [SQL Processing](../sql/sql-processing.md)
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
