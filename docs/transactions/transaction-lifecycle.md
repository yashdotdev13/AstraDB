# Transaction Lifecycle

This document describes the local transaction lifecycle implemented by
`astra-transaction` and its integration with the WAL-backed MVCC store.

> **Scope:** This page documents the current implementation. It does not
> claim distributed transaction coordination, serializable isolation, or
> automatic resolution of uncertain commits.

## 1. Responsibilities

The transaction subsystem is split across two modules:

  -----------------------------------------------------------------------
Component                           Responsibility
  ----------------------------------- -----------------------------------
`astra-transaction`                 Creates transactions, tracks active
transactions, stages mutations, and
coordinates commit/rollback

`astra-storage`                     Provides snapshots, MVCC reads,
WAL-backed batch persistence, and
snapshot tracking
  -----------------------------------------------------------------------

Important classes:

-   `TransactionManager<K, V>` --- entry point for `begin`,
    `getTransaction`, `commit`, and `rollback`
-   `Transaction<K, V>` --- transaction identity, read snapshot, staged
    mutations, and lifecycle state
-   `TransactionState` --- lifecycle state enum
-   `PendingMutation<K, V>` --- staged `PUT` or `DELETE`
-   `Snapshot` --- transaction ID plus read timestamp
-   `SnapshotManager` --- registry of active snapshots and oldest active
    timestamp
-   `WalBackedRocksDbMvccStore<K, V>` --- persists a committed batch
    through the WAL and RocksDB

## 2. Transaction states

The current state enum contains five values:

  -----------------------------------------------------------------------
State                               Meaning
  ----------------------------------- -----------------------------------
`ACTIVE`                            The transaction accepts reads and
staged mutations

`COMMITTING`                        The manager has started commit
processing

`COMMITTED`                         Commit processing completed
successfully

`ABORTED`                           The transaction was rolled back or
aborted before storage application

`IN_DOUBT`                          Storage application failed after
commit processing began, so the
outcome is treated as uncertain
  -----------------------------------------------------------------------

The normal successful path is:

``` text
ACTIVE -> COMMITTING -> COMMITTED
```

Rollback follows:

``` text
ACTIVE -> ABORTED
```

If commit timestamp generation fails, the manager marks the transaction
`ABORTED`. If the WAL-backed storage call throws, the manager marks it
`IN_DOUBT`.

A transaction in a terminal state cannot be used for further reads or
writes. `IN_DOUBT` also rejects further operations; the current manager
does not provide a resolution or retry API for this state.

## 3. Beginning a transaction

A caller starts a transaction through:

``` java
Transaction<String, String> tx = transactionManager.begin();
```

`TransactionManager.begin()` performs these steps:

1.  Generates a new `TransactionId`.
2.  Obtains a read timestamp from `TimestampOracle.now()`.
3.  Creates a `Snapshot` containing that transaction ID and timestamp.
4.  Registers the snapshot with `SnapshotManager`.
5.  Creates the `Transaction` using the ID, snapshot, and WAL-backed
    store.
6.  Adds the transaction to the in-memory active transaction registry.

The `Transaction` constructor checks that its ID matches the ID embedded
in the snapshot.

The snapshot timestamp is exposed through `getReadTimestamp()` and is
used for snapshot-visible reads.

### Active transaction tracking

The manager uses a `ConcurrentHashMap` keyed by `TransactionId`. The
snapshot manager separately tracks active snapshots in a concurrent map.

A transaction that completes normally is removed from the active
registry and its snapshot is released.

## 4. Staging writes

Writes are staged in the transaction object; they are not immediately
applied to RocksDB.

``` java
tx.put("account:42", "1000");
tx.delete("account:99");
```

`Transaction` stores pending mutations in a `LinkedHashMap` keyed by the
record key.

Consequences of this design:

-   Mutations remain in memory until commit.
-   The map preserves insertion order for distinct keys.
-   A later mutation for the same key replaces the earlier pending
    mutation.
-   A `PUT` requires a non-null key and value.
-   A `DELETE` requires a non-null key.

For example:

``` java
tx.put("user:1", "Alice");
tx.put("user:1", "Alicia");
tx.delete("user:1");
```

The final staged mutation for `user:1` is `DELETE`.

The transaction exposes a copy of its pending mutation list to the
manager during commit. Callers cannot directly mutate that internal
collection.

## 5. Reading inside a transaction

### Point reads

``` java
Optional<String> value = tx.get("account:42");
```

The read order is:

1.  Check whether the transaction has a pending mutation for the key.
2.  If the pending mutation is `PUT`, return its value.
3.  If it is `DELETE`, return empty.
4.  Otherwise, ask the storage layer for the version visible at the
    transaction's snapshot timestamp.

This implements **read-your-writes** for point reads.

### Scans

``` java
Map<String, String> rows = tx.scan();
```

The scan:

1.  Reads the entries visible at the transaction snapshot timestamp.
2.  Copies them into a `LinkedHashMap`.
3.  Applies pending mutations to that map.
4.  Removes keys with pending deletes and inserts/replaces keys with
    pending puts.
5.  Returns an unmodifiable map.

Thus, scans also include the transaction's own staged changes. The
returned map cannot be modified by the caller.

### Snapshot behavior

A transaction continues to read using its original snapshot timestamp,
even if another transaction commits a newer version later.

The transaction tests cover this behavior: an older transaction
continues to see the original value, while a transaction started after
the commit sees the updated value.

## 6. Commit lifecycle

The caller commits through:

``` java
transactionManager.commit(tx.getId());
```

The manager synchronizes on the transaction object so that commit,
rollback, and another commit for the same transaction cannot progress
concurrently.

For a transaction with pending mutations, the commit sequence is:

1.  Look up the transaction in the active registry.
2.  Acquire the transaction monitor.
3.  Transition `ACTIVE` to `COMMITTING`.
4.  Take a snapshot of the staged mutations.
5.  Convert each `PendingMutation` to a storage `BatchOperation`.
6.  Obtain a commit timestamp from `TimestampOracle.now()`.
7.  Call `store.applyBatch(operations, commitTimestamp)`.
8.  If storage returns successfully, transition to `COMMITTED`.
9.  Remove the transaction from the active registry and release its
    snapshot.

The storage layer applies the batch using its WAL-backed path. In the
current implementation, it serializes the operations, writes WAL `BEGIN`
and mutation records, writes and forces the WAL `COMMIT` record, and
then applies the operations to RocksDB as one batch.

The storage-level WAL transaction is created inside
`WalBackedRocksDbMvccStore.applyBatch()`. It generates its own
`TransactionId`; it is not passed the higher-level `TransactionId` held
by `TransactionManager`. The two identifiers therefore serve different
scopes in the current implementation.

### Empty transaction

If there are no pending mutations, the manager transitions the
transaction through `COMMITTING` to `COMMITTED`, then removes it from
the active registry and releases the snapshot. It does not call
`store.applyBatch()` for an empty transaction.

## 7. Rollback lifecycle

The caller rolls back through:

``` java
transactionManager.rollback(tx.getId());
```

The manager:

1.  Looks up the active transaction.
2.  Acquires the transaction monitor.
3.  Marks the transaction `ABORTED`.
4.  Clears its pending mutations.
5.  Removes it from the active registry.
6.  Releases its snapshot.

Because staged mutations have not yet been sent to the storage layer,
rollback discards them without applying them to RocksDB.

The current rollback method is for an `ACTIVE` transaction. It does not
resolve an `IN_DOUBT` transaction.

## 8. Commit failures and `IN_DOUBT`

The manager treats two failure points differently.

### Commit timestamp generation fails

If `TimestampOracle.now()` throws while obtaining the commit timestamp:

-   The transaction is marked `ABORTED`.
-   The transaction is removed from the active registry.
-   Its snapshot is released.
-   A `TransactionException` is thrown.

Storage application has not yet been invoked.

### WAL-backed storage application throws

If `store.applyBatch()` throws an `RocksDBException`, `IOException`, or
runtime exception:

-   The transaction is marked `IN_DOUBT`.
-   A `TransactionException` reports that the outcome is uncertain.
-   The transaction remains in the active registry.
-   Its snapshot remains registered.
-   Further reads, writes, commit, and rollback through the current API
    are rejected by state/manager checks.

This conservative state matters because the WAL commit may have become
durable before a later storage operation failed. The caller must not
assume that every thrown storage exception means the transaction
definitely did not commit.

**Current limitation:** there is no transaction-status recovery or
administrative resolution API for `IN_DOUBT` transactions in the
inspected transaction manager. The manager's active registry is in
memory; it is not reconstructed as a higher-level transaction registry
on restart.

## 9. Concurrency behavior

The implementation has several synchronization mechanisms:

-   `Transaction` synchronizes access to state and staged mutations.
-   `TransactionManager` synchronizes commit/rollback processing on the
    transaction instance.
-   The active transaction registry and snapshot registry use concurrent
    maps.
-   `WalBackedRocksDbMvccStore.applyBatch()` is synchronized at the
    store instance level.

The tests verify that:

-   Only one of two concurrent commits for the same transaction
    succeeds.
-   Concurrent commit and rollback are serialized; one outcome wins.
-   A completed transaction is removed from the active registry.
-   Its snapshot is released on successful commit or rollback.

These mechanisms protect the implemented transaction lifecycle. They do
**not**, by themselves, establish serializable isolation or conflict
detection between different transactions writing the same key.

## 10. Isolation and correctness boundaries

The current transaction API provides:

-   A fixed read timestamp per transaction.
-   Snapshot-visible reads and scans.
-   Read-your-writes behavior for staged mutations.
-   Atomic batch application through the storage layer.
-   In-memory tracking of active transactions and snapshots.

Do not infer the following guarantees from these mechanisms alone:

-   Serializable isolation.
-   Optimistic conflict detection or write-write validation.
-   Predicate/range-lock protection against phantoms.
-   Distributed atomic commit across nodes.
-   A durable, restart-recoverable transaction-manager registry.
-   Automatic resolution of `IN_DOUBT` transactions.

The transaction tests demonstrate snapshot stability and lifecycle
behavior, but the implementation shown here does not validate that a key
has remained unchanged since the transaction's read timestamp before
applying a write. Treat isolation claims conservatively.

## 11. Snapshot tracking and future MVCC cleanup

`SnapshotManager` supports:

``` java
snapshotManager.getOldestActiveTimestamp();
```

It computes the minimum timestamp among currently registered snapshots,
or returns empty when no snapshots are active.

This provides a useful boundary for future MVCC version-retention or
garbage-collection logic: versions potentially visible to an older
active snapshot must not be discarded merely because a newer transaction
has committed.

The current class tracks snapshots; it does not itself perform MVCC
garbage collection.

## 12. Example usage

``` java
Transaction<String, String> tx = transactionManager.begin();

try {
    tx.put("customer:101", "Asha");
    tx.put("customer:102", "Ravi");

    // Read-your-writes: this returns "Asha".
    String customer = tx.get("customer:101").orElseThrow();

    transactionManager.commit(tx.getId());
} catch (RuntimeException exception) {
    // Rollback is appropriate only if the transaction is still ACTIVE.
    // Do not treat an IN_DOUBT outcome as a confirmed rollback.
    if (tx.getState() == TransactionState.ACTIVE) {
        transactionManager.rollback(tx.getId());
    }
    throw exception;
}
```

In production-facing code, handle `IN_DOUBT` separately. A storage
exception during commit is not proof that the durable commit record is
absent.

## 13. Source code map

  -----------------------------------------------------------------------------------------------------------------------------
File                                                                                      What to inspect
  ----------------------------------------------------------------------------------------- -----------------------------------
`astra-transaction/src/main/java/io/astradb/transaction/TransactionManager.java`          Begin, commit, rollback, active
registry, error handling

`astra-transaction/src/main/java/io/astradb/transaction/Transaction.java`                 Staged mutations, point reads,
scans, state transitions

`astra-transaction/src/main/java/io/astradb/transaction/TransactionState.java`            Lifecycle states

`astra-transaction/src/main/java/io/astradb/transaction/mutation/PendingMutation.java`    PUT/DELETE representation

`astra-storage/src/main/java/io/astradb/storage/mvcc/Snapshot.java`                       Snapshot identity and timestamp

`astra-storage/src/main/java/io/astradb/storage/mvcc/SnapshotManager.java`                Active snapshot registration and
oldest timestamp

`astra-storage/src/main/java/io/astradb/storage/mvcc/TransactionId.java`                  Transaction identity type

`astra-storage/src/main/java/io/astradb/storage/rocksdb/WalBackedRocksDbMvccStore.java`   WAL-backed batch application and
recovery

`astra-transaction/src/test/java/io/astradb/transaction/TransactionManagerTest.java`      Lifecycle, snapshot, rollback,
failure, and concurrency tests
  -----------------------------------------------------------------------------------------------------------------------------

## 14. Running transaction tests

From the repository root in Windows PowerShell:

``` powershell
.\mvnw.cmd -pl astra-transaction -am test
```

To run only the transaction manager test class:

``` powershell
.\mvnw.cmd -pl astra-transaction -Dtest=TransactionManagerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

The `-am` option also builds required reactor modules.
