# Raft Log Replication

This document explains how AstraDB's Raft leader sends log entries to
followers, tracks per-follower progress, handles rejected replication
requests, advances the commit index, and catches up followers that have
fallen behind.

The implementation is primarily in `astra-raft`; HTTP transport is
provided by `astra-node`.

## 1. Replication in Raft

Raft replication keeps the nodes' logs aligned under a single elected
leader.

The leader: 1. Maintains a replication position for each follower. 2.
Sends entries using `AppendEntries`. 3. Checks each follower's response.
4. Advances that follower's replication position after success. 5.
   Retries from an earlier position after a consistency failure. 6.
   Advances the commit index when a majority has replicated an eligible
   entry.

A successful append response means the follower accepted the supplied
log prefix and entries. It is not by itself proof that the entry has
been committed or applied.

## 2. Main implementation components

  -----------------------------------------------------------------------
Component                           Responsibility
  ----------------------------------- -----------------------------------
`RaftHeartbeatManager`              Schedules heartbeats and
coordinates replication to all
configured peers

`RaftPeerReplicationState`          Tracks one follower's `nextIndex`
and `matchIndex`

`RaftPeerClient`                    Asynchronous transport abstraction
for Raft RPCs

`AppendEntriesRequest`              Carries the previous-log boundary,
entries, term, leader ID, and
leader commit index

`AppendEntriesHandler`              Validates and reconciles an
incoming replication request

`RaftCommitIndexTracker`            Advances the leader's commit index
using majority replication progress

`RaftStateMachineApplier`           Applies committed entries in log
order when configured
  -----------------------------------------------------------------------

## 3. Per-follower replication state

The leader maintains a `RaftPeerReplicationState` for every configured
peer.

It tracks two values:

  -----------------------------------------------------------------------
Field                               Meaning
  ----------------------------------- -----------------------------------
`nextIndex`                         The next log index the leader
intends to send to this follower

`matchIndex`                        The highest log index known to be
replicated successfully on this
follower
  -----------------------------------------------------------------------

When the heartbeat manager starts, it initializes each follower's
`nextIndex` to:

\[ `\text{leaderLastLogIndex}`{=tex} + 1 \]

The initial `matchIndex` is zero.

### Successful replication

When a follower successfully accepts entries through index (k),
`recordSuccess(k)` updates:

\[ `\text{matchIndex}`{=tex} = `\max`{=tex}(`\text{matchIndex}`{=tex},
k) \]

\[ `\text{nextIndex}`{=tex} = `\text{matchIndex}`{=tex} + 1 \]

The monotonic maximum prevents a late or older successful response from
reducing the leader's knowledge of follower progress.

### Failed replication

When a request fails because the follower rejects the previous-log
boundary, `recordFailure(attemptedNextIndex)` moves `nextIndex`
backwards by one, but only if the current `nextIndex` still equals the
index used by that failed request.

This check prevents a stale failure response from undoing progress made
by a newer request.

The lower bound is `matchIndex + 1`; known replicated progress is not
discarded.

## 4. Building an AppendEntries request

For a follower, the leader reads its current `nextIndex`.

It derives:

\[ `\text{previousLogIndex}`{=tex} = `\text{nextIndex}`{=tex} - 1 \]

The leader obtains the term at that previous index. Index zero is the
empty-log boundary and uses term zero.

The leader then loads entries from `nextIndex` through its current last
log index. If there are no new entries, it sends an empty entries list:
this is a heartbeat.

The request includes:

-   Current leader term
-   Leader node ID
-   Previous log index and term
-   Consecutive entries to append
-   Leader commit index

`AppendEntriesRequest` validates that the supplied entries are
consecutive and begin immediately after `previousLogIndex`.

``` mermaid
sequenceDiagram
    participant L as Leader
    participant F as Follower
    L->>L: Read follower nextIndex
    L->>L: Resolve previous index and term
    L->>L: Load entries from nextIndex
    L->>F: AppendEntries(term, prevIndex, prevTerm, entries, leaderCommit)
    F->>F: Validate term and previous-log match
    F->>F: Reconcile incoming entries
    F-->>L: AppendEntriesResponse(term, success)
    L->>L: Update matchIndex / nextIndex
```

## 5. Follower-side consistency check

`AppendEntriesHandler` first validates the leader term. A stale leader
is rejected. A current or higher term is accepted, and the node becomes
a follower as needed.

The follower then checks the previous-log boundary:

-   If `previousLogIndex` is zero, `previousLogTerm` must also be zero.
-   Otherwise, the follower must contain that index.
-   The term at that index must equal `previousLogTerm`.

If the boundary does not match, the follower returns an unsuccessful
response. The leader can then backtrack its `nextIndex` and retry.

This is how a leader discovers how far back it must go to find a
matching prefix.

## 6. Reconciling conflicting entries

After the previous-log boundary matches, the follower reconciles the
incoming entries.

The current handler follows these rules:

1.  It refuses entries at or before the snapshot's last included index.
2.  If an incoming entry does not exist locally, it appends that entry
    and the remaining incoming suffix.
3.  If an entry exists at the same index with a different term, it
    replaces the local suffix starting at that index.
4.  It refuses to overwrite an entry whose index is at or below the
    local commit index.
5.  If all supplied entries already match, no replacement is necessary.

The important safety boundary is that committed entries are not
overwritten.

A conflict is identified by index and term, not by comparing payload
bytes.

## 7. Asynchronous requests and stale responses

`RaftHeartbeatManager` sends replication requests asynchronously through
`RaftPeerClient`.

It keeps a request token per peer in `replicationRequestsInFlight`. This
prevents overlapping AppendEntries or snapshot-transfer requests to the
same peer.

When a response arrives, the manager checks that its token is still the
active token for that peer. A response belonging to an obsolete request
is ignored.

It also checks: - Whether the manager is still started and open -
Whether the node is still leader - Whether the request term still
matches the current term - Whether the response reports a higher term

A higher-term response causes the node to advance its term and stop
leader scheduling.

A failed transport future does not update `matchIndex`. A rejected
AppendEntries response moves `nextIndex` backwards for a retry.

## 8. Heartbeat scheduling

`RaftHeartbeatManager.start()` requires the node to already be leader.

It initializes per-peer replication state and schedules periodic
heartbeats using the caller-provided `ScheduledExecutorService` and
configured heartbeat interval.

`sendHeartbeats()`: 1. Stops scheduling if the manager is closed,
stopped, or the node is no longer leader. 2. Attempts to advance the
commit index using current replication progress. 3. Sends AppendEntries
or InstallSnapshot to each peer. 4. Isolates synchronous failures so one
peer does not prevent attempts to contact the others.

The manager does not own or shut down the supplied scheduler. `close()`
stops its own scheduling and clears in-flight request tracking.

## 9. Majority replication and commit index

The leader counts its own last log index as replicated. It also collects
each follower's `matchIndex`.

`RaftCommitIndexTracker` sorts these indexes in descending order and
selects the majority-replicated index. It advances the commit index only
when: - The candidate index is greater than the current commit index. -
The log entry at that index exists. - The entry's term equals the
leader's current term.

For a three-node cluster, the majority-replicated index is the
second-highest replicated index.

This is a key distinction:

-   `matchIndex` is the leader's replication knowledge for a follower.
-   `commitIndex` is the highest index the leader considers committed.
-   `lastApplied` is the highest committed entry already applied to the
    state machine.

When a commit index advances, the heartbeat manager invokes
`RaftStateMachineApplier` if one was configured.

## 10. Commit propagation to followers

An AppendEntries request carries the leader's current commit index.

On the follower, the handler advances its local commit index to no more
than the last log index it has:

\[ `\text{followerCommitIndex}`{=tex} =
`\min`{=tex}(`\text{leaderCommit}`{=tex},
`\text{followerLastLogIndex}`{=tex}) \]

This means commit propagation can require a later heartbeat after the
leader first replicates a new entry.

The three-node integration test explicitly checks this two-stage
behavior: 1. First request replicates the log entry while carrying the
old leader commit index. 2. The leader receives successful replication
responses and advances its commit index. 3. A subsequent AppendEntries
request carries the updated commit index. 4. Followers advance their
commit indexes.

## 11. Catching up an unavailable follower

The `shouldRecoverUnavailableFollowerAndReplicateMissingEntries`
integration scenario exercises recovery after a peer outage.

In the test: 1. Node 3 is made unavailable. 2. Node 1 becomes leader
using votes from itself and node 2. 3. The leader appends three entries.
4. Node 2 receives the entries and the leader commits them with a
   two-node majority. 5. Node 3 is made available again. 6. The leader
   retries replication until node 3 receives the missing entries. 7. A
   later heartbeat propagates the updated commit index.

The follower catches up through the normal replication protocol; the
leader does not need to copy the entire database directory.

## 12. Recovering a conflicting follower log

The `shouldRecoverConflictingFollowerLogOverHttp` integration scenario
starts with a follower whose uncommitted suffix conflicts with the
leader's log.

The leader sends AppendEntries requests. The follower rejects a request
when the previous-log index and term do not match. The leader backs up
`nextIndex` and retries until it finds a matching prefix. The follower
then replaces its conflicting uncommitted suffix with the leader's
entries.

The test verifies the resulting entry indexes, terms, and payloads.

This scenario demonstrates why the previous-log index and term are
included in every AppendEntries request.

## 13. Snapshot-based catch-up

If a follower's `nextIndex` is at or before the leader's compacted log
boundary, the leader cannot send the missing entries from its ordinary
log because those entries have been removed.

When a snapshot store is configured, `RaftHeartbeatManager` attempts to
send an `InstallSnapshot` request instead.

Before sending, it checks that: - A snapshot is available. - The
snapshot is not older than the leader's compacted boundary. - The
snapshot index is not beyond the leader's last log index. - The log term
at the snapshot index matches the snapshot's included term.

After a successful snapshot response, the leader records the snapshot
index as replicated progress for that follower. Subsequent AppendEntries
requests can continue from the next index.

Snapshot installation details are documented in [Raft
Consensus](raft-consensus.md).

## 14. HTTP replication transport

The core protocol uses the `RaftPeerClient` interface.
`HttpRaftPeerClient` implements it with asynchronous Java HTTP requests
and JSON serialization.

The relevant internal endpoints exposed by `RaftRpcController` are:

RPC               HTTP endpoint
  ----------------- ----------------------------------------
RequestVote       `POST /internal/raft/request-vote`
AppendEntries     `POST /internal/raft/append-entries`
InstallSnapshot   `POST /internal/raft/install-snapshot`

`HttpRaftPeerClient` resolves peer IDs to base addresses using
`RaftPeerAddressProvider`, appends the endpoint path, applies a request
timeout, and converts transport DTOs to and from the core Raft
request/response types.

Non-2xx HTTP responses and response-deserialization failures complete
the asynchronous operation exceptionally.

## 15. Current boundaries and limitations

-   **Fixed peer set:** The heartbeat manager receives a configured peer
    ID set. This document does not describe dynamic membership changes
    or joint consensus.
-   **One in-flight replication operation per peer:** The current
    manager serializes requests per peer rather than pipelining multiple
    batches.
-   **Backtracking strategy:** On an AppendEntries rejection,
    `nextIndex` is decremented by one. No conflict-term optimization is
    described by this implementation.
-   **Snapshot availability:** Snapshot transfer requires a configured
    snapshot store and a valid snapshot matching the leader's log
    boundary.
-   **Commit-index durability:** The inspected `RaftCommitIndex` is an
    in-memory monotonic tracker. Do not assume it is persisted across
    restart.
-   **Application integration:** State-machine application is optional
    in the heartbeat manager. Replicating opaque log payloads does not
    by itself prove that SQL or storage mutations are automatically
    replicated.
-   **Operational guarantees:** The integration tests cover three-node
    replication, commit propagation, unavailable-follower catch-up, and
    conflicting suffix repair. They do not establish production
    readiness under every crash, partition, or disk-failure scenario.

## 16. Source code map

Core replication:

``` text
astra-raft/src/main/java/io/astradb/raft/
├── election/
│   ├── RaftHeartbeatManager.java
│   ├── RaftPeerReplicationState.java
│   ├── RaftPeerClient.java
│   └── RaftCommitIndexTracker.java
├── rpc/
│   ├── AppendEntriesRequest.java
│   ├── AppendEntriesResponse.java
│   └── AppendEntriesHandler.java
├── log/
│   ├── RaftLogEntry.java
│   └── RaftLogStore.java
└── state/
    ├── RaftCommitIndex.java
    └── RaftStateMachineApplier.java
```

HTTP transport:

``` text
astra-node/src/main/java/io/astradb/node/transport/
├── HttpRaftPeerClient.java
├── RaftRpcController.java
├── RaftPeerAddressProvider.java
└── dto/
```

Relevant integration tests:

``` text
astra-node/src/test/java/io/astradb/node/transport/
└── ThreeNodeRaftIntegrationTests.java

astra-raft/src/test/java/io/astradb/raft/
├── AppendEntriesHandlerTests.java
├── RaftPeerReplicationStateTests.java
└── RaftCommitIndexTrackerTests.java
```

## 17. Related documentation

-   [Raft Consensus](raft-consensus.md)
-   [Sharding](sharding.md)
-   [Module Structure](../architecture/module-structure.md)
-   [Data Flow](../architecture/data-flow.md)
-   [Storage Engine](../storage/storage-engine.md)
-   [Write-Ahead Log](../storage/write-ahead-log.md)
