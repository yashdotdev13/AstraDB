# Raft Consensus

This document explains the Raft consensus implementation in AstraDB:
node roles and terms, leader election, log replication, commit-index
advancement, state-machine application, and snapshot transfer.

The core implementation is in the `astra-raft` module. HTTP transport
and node-level wiring live in `astra-node`.

## 1. Why Raft is used

A distributed database may have multiple nodes that need to agree on the
order of operations. If each node independently accepts and applies
commands, replicas can diverge.

Raft provides a protocol for a group of nodes to agree on an ordered
replicated log. A leader coordinates log replication. Once an entry is
committed, replicas can apply it to their state machines in log order.

AstraDB contains implementations for election, AppendEntries
replication, commit tracking, state-machine application, and snapshot
installation. This document describes the code that exists; it does not
claim that every database operation is already routed through a fully
production-ready replicated state machine.

## 2. Module responsibilities

  -----------------------------------------------------------------------
Module / package                    Responsibility
  ----------------------------------- -----------------------------------
`astra-raft`                        Raft state, election, log
abstractions, RPC handlers,
replication, commit tracking,
snapshots

`astra-node`                        HTTP peer client, HTTP RPC
controllers, configuration and
node-level wiring

`astra-storage`                     Database storage engine; separate
from the Raft replicated log
abstraction
  -----------------------------------------------------------------------

Important core packages inside `astra-raft`:

``` text
io.astradb.raft
├── election/   # election coordinator, heartbeat manager, peer replication state
├── log/        # replicated log entries, serializer, log store
├── metadata/   # persistent term and vote metadata
├── rpc/        # RequestVote, AppendEntries, InstallSnapshot handlers and DTOs
├── snapshot/   # snapshot model and snapshot stores
└── state/      # node role, commit index, state-machine application
```

## 3. Raft node roles

A node has one of three roles:

  -----------------------------------------------------------------------
Role                                Responsibility
  ----------------------------------- -----------------------------------
FOLLOWER                            Responds to vote and leader
replication requests

CANDIDATE                           Starts an election and requests
votes

LEADER                              Sends periodic AppendEntries
requests and coordinates
replication
  -----------------------------------------------------------------------

`RaftRole` defines these three states.

`RaftNodeState` owns: - `currentTerm` - `votedFor` - `role`

The term and vote are loaded from `RaftMetadataStore` at construction.
The in-memory role starts as `FOLLOWER`.

### Term and vote persistence

A term identifies an election generation. When a node starts an
election, `startElection(candidateId)`: 1. Increments the current term.
2. Persists the new term and candidate vote through `RaftMetadataStore`.
3. Updates the in-memory term and vote. 4. Changes the role to
   `CANDIDATE`.

When the node observes a higher term, it persists that term, clears its
vote, and becomes a follower.

The vote is persisted before a successful vote response is granted. This
prevents a restart from forgetting a vote already cast in the current
term.

## 4. Leader election

`RaftElectionCoordinator` coordinates elections.

``` mermaid
stateDiagram-v2
    [*] --> FOLLOWER
    FOLLOWER --> CANDIDATE: election timeout
    CANDIDATE --> LEADER: majority votes
    CANDIDATE --> FOLLOWER: higher term observed
    CANDIDATE --> CANDIDATE: election retry
    LEADER --> FOLLOWER: higher term observed
```

### Election sequence

1.  A follower's randomized election timeout expires.
2.  The coordinator calls `RaftNodeState.startElection(localNodeId)`.
3.  The candidate votes for itself.
4.  It creates a `RequestVoteRequest` containing the new term, candidate
    ID, last log index, and last log term.
5.  It sends the request asynchronously to configured peers through
    `RaftPeerClient`.
6.  `VoteCounter` records responses and checks whether a majority has
    been reached.
7.  If a majority is reached and the node is still a candidate in the
    same term, it becomes leader.
8.  If a response reports a higher term, the node advances its term and
    steps down.

The coordinator guards against stale responses from an earlier election.
A response from an old election cannot make the node leader in a newer
term.

### Majority calculation

For a cluster of (N) voting members, a majority is:

\[ `\text{majority}`{=tex} =
`\left`{=tex}`\lfloor `{=tex}`\frac{N}{2}`{=tex}
`\right`{=tex}`\rfloor `{=tex}+ 1 \]

The election vote counter includes the candidate's self-vote.

For a three-node cluster, two votes are sufficient. One unavailable
follower does not prevent the other two nodes from electing a leader.

### Election timeout scheduling

When configured with an `ElectionTimeout` and scheduler, the coordinator
schedules randomized timeouts and retries unsuccessful elections.

`resetElectionTimeout()` invalidates an active election and schedules a
fresh timeout after valid leader communication. `stop()` stops
scheduling and invalidates the active election; `close()` shuts down the
coordinator lifecycle.

## 5. RequestVote handling

`RequestVoteHandler` processes incoming vote requests.

The node grants a vote only when: - The request term is not older than
the local term. - The candidate's log is at least as up to date as the
local log. - The node has not already voted for a different candidate in
that term.

### Log freshness rule

The candidate's last log term is compared first:

1.  A candidate with a higher last log term is considered more up to
    date.
2.  If last log terms are equal, the candidate must have a last log
    index greater than or equal to the local last log index.

`RaftNodeState.handleVoteRequest` performs the term and vote transition
atomically with respect to other synchronized node-state operations. It
persists a higher term before evaluating log freshness and persists a
granted vote before returning success.

## 6. Replicated log

Each `RaftLogEntry` contains:

Field       Meaning
  ----------- -------------------------------------
`index`     Position in the replicated log
`term`      Term in which the entry was created
`payload`   Serialized command or data

The constructor requires positive index and term values and defensively
copies the payload.

`RaftLogStore` defines the persistent log abstraction:

-   Append one entry or a consecutive batch.
-   Read an entry or index range.
-   Retrieve last log index and term.
-   Truncate or replace a suffix.
-   Flush pending writes.
-   Track a snapshot boundary and compact an old prefix.

`RocksDbRaftLogStore` is the RocksDB-backed implementation.

The Raft log is conceptually distinct from the database storage engine's
WAL. The Raft log records commands for replication between nodes; the
storage WAL protects local storage mutations and recovery.

## 7. AppendEntries and follower replication

The leader sends periodic `AppendEntries` requests. The same RPC is used
for empty heartbeats and for log replication.

Each request carries the leader term, previous log index and term,
entries to append, and the leader's commit index.

`AppendEntriesHandler` processes the request in this order:

1.  Reject a stale leader term.
2.  Accept the leader term and become a follower when appropriate.
3.  Reset the election timeout after valid leader communication.
4.  Verify that the local log contains the previous entry with the
    expected term.
5.  Reconcile incoming entries.
6.  Advance the follower commit index, bounded by the local last log
    index.
7.  Apply newly committed entries when a state-machine applier is
    configured.

### Log matching and conflict handling

The previous-log check ensures that the follower and leader agree at the
replication boundary.

During reconciliation: - Entries already covered by a snapshot boundary
are not appended or overwritten. - If an incoming entry is absent
locally, the remaining incoming suffix is appended. - If an existing
entry at the same index has a different term, the conflicting suffix is
replaced. - The handler refuses to overwrite an entry at or below the
local commit index.

This is the log consistency mechanism used by the current handler.

## 8. Leader replication progress

`RaftHeartbeatManager` sends periodic AppendEntries requests and tracks
replication progress per peer.

When the manager starts, it initializes each peer's `nextIndex` to the
leader's last log index plus one.

For each peer, it uses the replication state to determine which entries
to send. If a follower rejects an AppendEntries request because its
previous-log boundary does not match, the leader backs up its next index
and retries. When the follower is behind the leader's compacted log
prefix, the manager can send an InstallSnapshot request instead.

The manager avoids overlapping replication requests to the same peer. A
failure communicating with one peer does not prevent attempts to
replicate to other peers.

A higher-term response causes the leader to step down.

## 9. Commit index

The commit index is the highest log index known to be committed.

`RaftCommitIndex` stores a monotonically increasing index. It cannot
move backwards.

### Leader-side commit tracking

`RaftCommitIndexTracker` receives the replicated indexes for all cluster
members.

It: 1. Validates that one index is supplied for each cluster member. 2.
Sorts the indexes in descending order. 3. Selects the
majority-replicated index. 4. Checks the term of the candidate index. 5.
Advances the commit index only if that entry belongs to the leader's
current term.

The current-term check is important: the tracker does not advance the
commit index to an older-term entry solely because it appears on a
majority. A current-term entry replicated on a majority can indirectly
commit preceding entries.

### Follower-side commit propagation

The leader includes its commit index in AppendEntries. The follower
advances its own commit index to:

\[ `\min`{=tex}(`\text{leaderCommit}`{=tex},
`\text{localLastLogIndex}`{=tex}) \]

This prevents a follower from committing an entry it has not replicated.

## 10. Applying committed entries

Replication and commitment are separate from applying commands to
application state.

`RaftStateMachineApplier` tracks `lastApplied` and applies committed log
entries in ascending index order:

``` mermaid
flowchart TD
    A["Leader replicates log entry"] --> B["Entry reaches majority"]
    B --> C["Commit index advances"]
    C --> D["StateMachineApplier checks lastApplied"]
    D --> E["Load next committed log entry"]
    E --> F["Apply payload to state machine"]
    F --> G["Advance lastApplied"]
    G --> D
```

The applier advances `lastApplied` only after `stateMachine.apply(...)`
returns successfully. If the next committed log entry is missing, it
throws an exception rather than silently skipping the index.

The actual application behavior is supplied through the
`RaftStateMachine` interface. The applier does not itself interpret SQL
or understand database commands.

## 11. Snapshots and log compaction

Snapshots allow a node to restore application state without replaying
every log entry from the beginning.

`RaftSnapshot` contains: - `lastIncludedIndex` - `lastIncludedTerm` -
Snapshot data bytes - Creation timestamp

The byte array is defensively copied.

`RaftSnapshotStore` abstracts snapshot persistence. The repository
includes in-memory and RocksDB-backed implementations.

### Installing a snapshot

`InstallSnapshotHandler`: 1. Rejects a stale leader term. 2. Resets the
election timeout. 3. Rejects an older snapshot than the one already
persisted. 4. Checks whether an equal-index snapshot represents
identical history and data. 5. Avoids replacing state already
represented by the committed log. 6. Persists the new snapshot. 7.
Restores application state and advances commit/applied progress. 8.
Installs the snapshot boundary in the log store.

The log store can preserve a suffix when the local entry at the snapshot
index has the same term. Otherwise, it discards the retained log suffix
as required by the boundary installation logic.

### Snapshot replication

When a follower's `nextIndex` is at or before the leader's last included
snapshot index, `RaftHeartbeatManager` sends an InstallSnapshot request
rather than trying to send log entries that have already been compacted.

## 12. HTTP transport in astra-node

The core Raft module depends on the `RaftPeerClient` abstraction rather
than a specific HTTP library.

The `astra-node` module provides: - `HttpRaftPeerClient` --- sends Raft
requests to peer nodes. - `RaftRpcController` --- exposes incoming Raft
RPC endpoints. - `RaftPeerAddressProvider` --- resolves peer IDs to
addresses. - RPC DTOs --- transport representations of vote,
AppendEntries, and snapshot messages. - Configuration classes ---
configure Raft consensus and storage.

This keeps the consensus logic separate from its transport
implementation.

## 13. Three-node integration scenario

`ThreeNodeRaftIntegrationTests` exercises a three-node HTTP-based
scenario.

The test: 1. Starts three node HTTP servers. 2. Configures each node
with the other two peers. 3. Elects node 1 as leader using a majority.
4. Starts the leader heartbeat manager. 5. Appends a log entry on the
   leader. 6. Replicates it to both followers. 7. Advances the leader
   commit index after majority replication. 8. Sends another AppendEntries
   round to propagate the updated commit index. 9. Verifies that all three
   nodes have the entry and commit index.

A second scenario makes one follower unavailable, verifies that the
remaining two nodes can elect a leader and commit entries, then restores
the follower and verifies it catches up.

These tests demonstrate specific protocol paths; they are not a
substitute for a complete fault-injection, durability, or
production-readiness evaluation.

## 14. Current implementation boundaries

Keep these distinctions in mind when describing AstraDB's Raft support:

1.  **Consensus module vs database integration:** The Raft protocol
    components exist, but do not assume every SQL or storage mutation is
    automatically submitted through the replicated state machine.
2.  **Payload semantics:** Raft log payloads are opaque byte arrays to
    the consensus layer. The configured state machine defines how they
    are interpreted.
3.  **Local persistence:** Term/vote metadata, Raft log entries, and
    snapshots have storage abstractions and RocksDB implementations.
    Their existence does not alone prove end-to-end crash safety for
    every database operation.
4.  **Commit index persistence:** `RaftCommitIndex` is an in-memory
    monotonic tracker in the inspected implementation. Do not describe
    it as durably persisted unless a separate recovery mechanism is
    added.
5.  **Configuration changes:** The inspected code uses a configured peer
    set and cluster size. A dynamic joint-consensus membership-change
    protocol is not represented in this guide.
6.  **Operational readiness:** The three-node integration test covers
    election, replication, commit propagation, and follower catch-up. It
    does not establish production readiness under every network
    partition, disk failure, or process crash.

## 15. Source code map

``` text
astra-raft/src/main/java/io/astradb/raft/
├── election/
│   ├── ElectionTimeout.java
│   ├── RaftCommitIndexTracker.java
│   ├── RaftElectionCoordinator.java
│   ├── RaftHeartbeatManager.java
│   ├── RaftPeerClient.java
│   └── RaftPeerReplicationState.java
├── log/
│   ├── RaftLogEntry.java
│   ├── RaftLogStore.java
│   └── RocksDbRaftLogStore.java
├── metadata/
│   ├── RaftMetadata.java
│   └── RaftMetadataStore.java
├── rpc/
│   ├── RequestVoteHandler.java
│   ├── AppendEntriesHandler.java
│   └── InstallSnapshotHandler.java
├── snapshot/
│   ├── RaftSnapshot.java
│   ├── RaftSnapshotStore.java
│   └── RocksDbRaftSnapshotStore.java
└── state/
    ├── RaftNodeState.java
    ├── RaftRole.java
    ├── RaftCommitIndex.java
    ├── RaftStateMachine.java
    └── RaftStateMachineApplier.java
```

Node transport and configuration:

``` text
astra-node/src/main/java/io/astradb/node/
├── config/
│   ├── RaftConsensusConfiguration.java
│   └── RaftStorageConfiguration.java
└── transport/
    ├── HttpRaftPeerClient.java
    ├── RaftPeerAddressProvider.java
    ├── RaftRpcController.java
    └── dto/
```

## 16. Related documentation

-   [Module Structure](../architecture/module-structure.md)
-   [Data Flow](../architecture/data-flow.md)
-   [Storage Engine](../storage/storage-engine.md)
-   [Write-Ahead Log](../storage/write-ahead-log.md)
-   [Replication](replication.md)
-   [Sharding](sharding.md)
