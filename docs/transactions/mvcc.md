# Multi-Version Concurrency Control (MVCC)

This document explains the MVCC model implemented in ASTRA-DB's storage
layer: how versions are represented, how a snapshot chooses a visible
version, how deletes work, and how the persistent RocksDB implementation
stores version chains.

> **Scope:** This page describes the current storage implementation.
> Snapshot-based visibility is implemented; this page does not claim
> full serializable isolation, write-conflict detection, or MVCC garbage
> collection.

## 1. What MVCC means in ASTRA-DB

Multi-Version Concurrency Control keeps more than one version of a key
instead of overwriting its previous value in place.

Each version is associated with a `HybridTimestamp`. A read supplies a
snapshot timestamp, and the storage layer returns the newest version
whose timestamp is less than or equal to that snapshot timestamp.

For example, consider the following versions of `account:42`:

    Version timestamp Value
  ------------------- -------
                  100 `500`
                  200 `700`
                  300 `900`

A reader with snapshot timestamp `150` sees `500`. A reader at timestamp
`250` sees `700`. A reader at timestamp `300` sees `900`.

A newer write does not change what an older snapshot sees.

## 2. Main MVCC classes

The core implementation is in `astra-storage`.

  -----------------------------------------------------------------------
Class                               Responsibility
  ----------------------------------- -----------------------------------
`MvccStore<K, V>`                   In-memory map of keys to version
chains

`VersionChain<V>`                   Ordered versions belonging to one
key

`VersionedValue<V>`                 Immutable value version or deletion
tombstone

`VisibilityChecker`                 Compares a version timestamp with a
snapshot timestamp

`Snapshot`                          Transaction identity and fixed read
timestamp

`SnapshotManager`                   Tracks active snapshots and finds
the oldest active timestamp

`TransactionId`                     Immutable UUID-based transaction
identity

`RocksDbMvccStore<K, V>`            Persistent RocksDB implementation
of version chains
  -----------------------------------------------------------------------

The higher-level transaction API is described in [Transaction
Lifecycle](../transactions/transaction-lifecycle.md).

## 3. VersionedValue: one version of a key

`VersionedValue<V>` is immutable and contains:

-   `HybridTimestamp timestamp`
-   `V value`
-   `boolean tombstone`

A normal version is created with:

``` java
VersionedValue<String> version =
    VersionedValue.of(timestamp, "Alice");
```

A deletion is represented by a tombstone:

``` java
VersionedValue<String> deleted =
    VersionedValue.tombstone(timestamp);
```

The constructor enforces two invariants:

-   A tombstone must not contain a value.
-   A non-tombstone version must contain a non-null value.

A tombstone is not the same as removing the key's complete history. It
is a timestamped version that tells readers the key is deleted from that
point onward.

## 4. VersionChain: history for one key

`VersionChain<V>` maintains the versions for one key in descending
timestamp order: newest first.

Example:

``` text
key: account:42

Newest
  timestamp=300 -> value=900
  timestamp=200 -> value=700
  timestamp=100 -> value=500
Oldest
```

When `add()` receives a version, it scans the list and inserts the new
version before the first older version. If a version with the same
timestamp already exists, it throws `IllegalArgumentException`.

The chain synchronizes its operations:

-   `add()`
-   `get()`
-   `getVersions()`
-   `size()`
-   `isEmpty()`

`getVersions()` returns an unmodifiable copy, not the mutable internal
list.

### Complexity note

The current in-memory `VersionChain` uses an `ArrayList` and linear
search for insertion and visibility lookup. Insertion can require
shifting list elements, and lookup scans versions until it finds the
first visible one. This is a straightforward implementation, not a
logarithmic-time version index.

## 5. Visibility rule

The visibility rule is implemented by `VisibilityChecker.isVisible()`:

``` java
version.getTimestamp().compareTo(snapshotTimestamp) <= 0
```

A version is visible when its timestamp is earlier than or equal to the
snapshot timestamp.

The comparison uses the complete `HybridTimestamp`, including its
logical counter, not just physical time.

For a chain stored newest first, `VersionChain.get(snapshotTimestamp)`:

1.  Iterates from newest to oldest.
2.  Finds the first version visible to the snapshot.
3.  Returns empty if that version is a tombstone.
4.  Otherwise returns that version's value.
5.  Returns empty if no version is visible.

The first visible version is the newest version that the snapshot is
allowed to observe.

## 6. Example: two snapshots see different values

Suppose a key has these versions:

``` text
timestamp 300 -> "new"
timestamp 200 -> "updated"
timestamp 100 -> "original"
```

Then:

    Snapshot timestamp   Visible version Read result
  -------------------- ----------------- -------------
                    50              none empty
                   100               100 `original`
                   150               100 `original`
                   200               200 `updated`
                   250               200 `updated`
                   300               300 `new`

This is the key property that allows an older transaction to continue
reading from its original snapshot while later writes are added.

## 7. Deletes use tombstones

A delete adds a tombstone at a timestamp; it does not erase older
versions.

Example:

``` text
timestamp 300 -> tombstone
timestamp 200 -> "active"
timestamp 100 -> "created"
```

Visibility behaves as follows:

    Snapshot timestamp Result
  -------------------- -----------
                   150 `created`
                   250 `active`
                   300 empty
                   400 empty

The tombstone is visible at timestamp 300 and later. An older snapshot
can still read the earlier value.

A key can also be recreated by adding a new value version after the
tombstone:

``` text
timestamp 400 -> "recreated"
timestamp 300 -> tombstone
timestamp 200 -> "active"
```

A snapshot at 250 sees `active`; one at 350 sees empty; one at 400 sees
`recreated`.

## 8. Snapshot and SnapshotManager

A `Snapshot` contains:

-   `TransactionId`
-   `HybridTimestamp`

It is immutable. The timestamp establishes the transaction's read
boundary.

`SnapshotManager` keeps active snapshots in a `ConcurrentHashMap` keyed
by transaction ID.

Its main operations are:

-   `register(snapshot)` --- adds a snapshot and rejects a duplicate
    transaction ID.
-   `get(transactionId)` --- retrieves an active snapshot.
-   `release(transactionId)` --- removes a snapshot.
-   `getOldestActiveTimestamp()` --- returns the minimum timestamp among
    active snapshots.
-   `size()` and `isEmpty()` --- expose registry state.

The transaction manager registers a snapshot when a transaction begins
and releases it when the transaction completes normally.

### Why track the oldest active timestamp?

Suppose active transactions have snapshots at 100, 200, and 300. The
oldest active timestamp is 100.

A future MVCC garbage collector could use this boundary when deciding
which old versions are no longer needed by any active snapshot. Versions
that might still be visible to timestamp 100 cannot safely be discarded
merely because newer versions exist.

`SnapshotManager` only calculates and exposes the boundary. It does not
currently perform version cleanup or garbage collection.

## 9. In-memory MvccStore

`MvccStore<K, V>` stores:

``` text
ConcurrentHashMap<K, VersionChain<V>>
```

Its operations include:

-   `put(key, value, timestamp)` --- creates or finds the key's chain
    and adds a value version.
-   `delete(key, timestamp)` --- adds a tombstone.
-   `get(key, snapshotTimestamp)` --- reads the version visible to the
    supplied snapshot.
-   `size()` and `isEmpty()` --- report tracked key-chain count.
-   `clear()` --- clears all chains.

The map is concurrent, and each `VersionChain` synchronizes its own
operations.

The in-memory store also has a `recover(List<WalRecord>)` method that
applies PUT and DELETE records and ignores transaction markers. Its
current implementation converts serialized keys and values using
`new String(...)`; do not assume this generic recovery path preserves
arbitrary application-specific key/value encodings. The persistent
WAL-backed RocksDB path uses configured serializers instead.

## 10. Persistent MVCC with RocksDB

`RocksDbMvccStore<K, V>` persists a serialized version chain for each
serialized key.

Conceptually:

``` text
RocksDB
  serialized key A -> serialized VersionChain(A)
  serialized key B -> serialized VersionChain(B)
  serialized key C -> serialized VersionChain(C)
```

The chain serializer stores the versions, including tombstones, for that
key.

### Writes

For `put()` and `delete()`:

1.  Acquire the snapshot read lock.
2.  Acquire the key's striped lock.
3.  Read the existing version chain from RocksDB.
4.  Add a value version or tombstone.
5.  Serialize the key and updated chain.
6.  Write the updated chain to RocksDB.
7.  Release the key lock and snapshot read lock.

### Reads

`get(key, timestamp)` reads the chain for the key and delegates
visibility selection to `VersionChain.get(timestamp)`.

`scan(timestamp)` iterates over RocksDB entries, deserializes each key
and chain, selects the version visible to the timestamp, and returns an
unmodifiable map of visible values.

### Atomic batch writes

`applyBatch(operations, timestamp)` applies multiple key mutations with
a RocksDB `WriteBatch`.

The implementation:

-   Rejects an empty batch.
-   Rejects duplicate keys within one batch.
-   Acquires the relevant striped key locks in sorted lock-index order.
-   Builds updated version chains.
-   Adds all serialized key/chain writes to one RocksDB `WriteBatch`.
-   Writes the batch, then releases the locks.

The duplicate-key restriction exists because one batch timestamp cannot
represent multiple versions of the same key in this implementation.

### Locking

The persistent store has 256 striped `ReentrantLock` instances. A key
maps to a stripe using its hash code.

Different keys can share a stripe, so they may serialize unnecessarily.
Keys mapping to the same stripe are protected by the same lock.

The store also has a `ReentrantReadWriteLock`:

-   Normal reads and writes acquire its read lock.
-   Snapshot export, restoration, and close acquire its write lock.

This prevents normal operations from overlapping a full snapshot export
or restoration.

## 11. How MVCC connects to transactions and the WAL

The transaction manager creates a snapshot at transaction begin. The
transaction uses that snapshot timestamp for reads and scans.

Writes are first staged in the transaction's in-memory pending-mutation
map. On commit, the manager obtains a commit timestamp and sends the
mutations to `WalBackedRocksDbMvccStore.applyBatch()`.

The WAL-backed store records the batch in the WAL before applying the
corresponding version-chain updates to RocksDB.

Keep the responsibilities distinct:

-   MVCC determines which version a snapshot can see.
-   The transaction manager stages mutations and coordinates the local
    transaction lifecycle.
-   The WAL provides the persistence/recovery log for storage batches.
-   RocksDB stores the serialized version chains.

The storage WAL's internal transaction identifier is generated by the
WAL-backed store; it is separate from the higher-level transaction ID
currently held by `Transaction`.

## 12. Important current limitations

The inspected implementation provides timestamp-based version
visibility, tombstones, active snapshot tracking, persistent version
chains, and atomic RocksDB batch application.

The following capabilities should not be assumed unless implemented
separately:

-   **Serializable isolation:** snapshot visibility alone does not
    prevent all write skew or predicate anomalies.
-   **Write-write conflict detection:** the transaction manager does not
    validate that a key has remained unchanged since the transaction's
    read timestamp before applying its staged write.
-   **Predicate locking:** no predicate/range-lock mechanism is shown in
    these MVCC classes.
-   **MVCC garbage collection:** `SnapshotManager` exposes the oldest
    active timestamp but does not prune old versions.
-   **Bounded version-chain growth:** no compaction policy is
    implemented in `VersionChain`.
-   **Distributed transaction atomicity:** local MVCC and WAL behavior
    do not by themselves provide cross-node commit guarantees.

These boundaries are important when describing the current isolation and
durability model.

## 13. Tests to explore

The storage test suite includes:

  -----------------------------------------------------------------------
Test                                What it verifies
  ----------------------------------- -----------------------------------
`VisibilityCheckerTest`             Before/equal/after timestamp
visibility, logical counter
comparison, tombstone visibility

`VersionChainTest`                  Version ordering, reads, duplicate
timestamp behavior

`VersionedValueTest`                Value/tombstone invariants

`SnapshotManagerTest`               Registration, release, and oldest
active timestamp

`MvccIntegrationTest`               Concurrent snapshot reads, deletion
visibility, recreation, and
independent key chains

`MvccStoreTests`                    In-memory store behavior

`TransactionManagerTest`            Transaction-level snapshot
stability and read-your-writes
  -----------------------------------------------------------------------

Run storage tests from the repository root in Windows PowerShell:

``` powershell
.\mvnw.cmd -pl astra-storage -am test
```

Run the MVCC integration test class:

``` powershell
.\mvnw.cmd -pl astra-storage -Dtest=MvccIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 14. Source code map

  -----------------------------------------------------------------------------------------------------------------------------
File                                                                                      Purpose
  ----------------------------------------------------------------------------------------- -----------------------------------
`astra-storage/src/main/java/io/astradb/storage/mvcc/VersionedValue.java`                 Immutable version and tombstone
model

`astra-storage/src/main/java/io/astradb/storage/mvcc/VersionChain.java`                   Ordered per-key version history and
snapshot lookup

`astra-storage/src/main/java/io/astradb/storage/mvcc/VisibilityChecker.java`              Timestamp visibility comparison

`astra-storage/src/main/java/io/astradb/storage/mvcc/Snapshot.java`                       Snapshot identity and timestamp

`astra-storage/src/main/java/io/astradb/storage/mvcc/SnapshotManager.java`                Active snapshot registry

`astra-storage/src/main/java/io/astradb/storage/mvcc/TransactionId.java`                  UUID transaction identity

`astra-storage/src/main/java/io/astradb/storage/mvcc/MvccStore.java`                      In-memory MVCC implementation

`astra-storage/src/main/java/io/astradb/storage/rocksdb/RocksDbMvccStore.java`            Persistent RocksDB version chains

`astra-storage/src/main/java/io/astradb/storage/rocksdb/WalBackedRocksDbMvccStore.java`   WAL-backed persistence and recovery

`astra-storage/src/test/java/io/astradb/storage/mvcc/MvccIntegrationTest.java`            End-to-end MVCC visibility examples
-----------------------------------------------------------------------------------------------------------------------------
