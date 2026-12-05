# Storage Engine

## 1. Purpose and scope

The `astra-storage` module provides AstraDB's persistent key-value
storage layer and the storage-side primitives used to maintain multiple
versions of a key.

The current implementation is built around:

-   **RocksDB** as the embedded persistent key-value database.
-   **MVCC version chains** stored as serialized values.
-   **Write batches** for atomic application of a group of key mutations
    inside RocksDB.
-   **A write-ahead log (WAL)** for recording transaction operations
    before applying them to RocksDB.
-   **Checkpoints and recovery** for restoring a snapshot and replaying
    committed WAL transactions after the checkpoint boundary.

RocksDB is an embedded key-value engine. It does not parse SQL, create
relational query plans, or independently provide AstraDB's transaction
semantics. Those responsibilities belong to higher layers and to
AstraDB's own storage and transaction abstractions.

## 2. Module location and dependency boundary

The storage module is `astra-storage`. Its Maven POM depends on:

-   `astra-common`, for shared types such as `HybridTimestamp`.
-   `rocksdbjni`, the Java binding for RocksDB.
-   JUnit Jupiter in test scope.

The module contains three closely related areas:

  ------------------------------------------------------------------------------
Area                    Package                        Responsibility
  ----------------------- ------------------------------ -----------------------
RocksDB integration     `io.astradb.storage.rocksdb`   Persistent key-value
operations,
serialization, MVCC
persistence, snapshot
export and restore

MVCC primitives         `io.astradb.storage.mvcc`      Version chains, version
values, transaction
identifiers, snapshots
and visibility

WAL                     `io.astradb.storage.wal`       Log records,
append/read operations,
checkpoints and
recovery
  ------------------------------------------------------------------------------

The storage module is not the SQL planner or physical query executor. It
provides persistence and version-aware read/write primitives that higher
layers can use.

## 3. Storage layers

``` mermaid
flowchart TD
    A["Higher-level AstraDB components"] --> B["WalBackedRocksDbMvccStore"]
    B --> C["RocksDbMvccStore"]
    B --> D["WalManager / WalCheckpointStore"]
    C --> E["RocksDbStore"]
    C --> F["KeySerializer / VersionChainSerializer"]
    E --> G["RocksDB"]
    D --> H["WAL file"]
    D --> I["Checkpoint file"]
```

### 3.1 `RocksDbStore`

`RocksDbStore` is the low-level wrapper around the RocksDB Java API.

Its current API includes:

-   `open(Path)`: opens or creates a database directory.
-   `put(byte[], byte[])`: stores a key/value pair.
-   `get(byte[])`: retrieves a value, returning `null` when the key is
    absent.
-   `delete(byte[])`: removes a key.
-   `write(WriteBatch, boolean)`: applies a RocksDB batch, with a
    synchronous-write option.
-   `writeBatch(...)`: translates AstraDB batch operations into a
    RocksDB `WriteBatch`.
-   `readAll()`: iterates over the database and returns its entries.
-   `replaceAll(...)`: replaces the existing entries using a write
    batch.
-   `flush()`: requests a RocksDB flush and waits for it.
-   `close()`: closes the RocksDB database and its options.

The class loads the native RocksDB library and configures the database
to be created when it does not already exist.

A `WriteBatch` groups multiple RocksDB mutations into one atomic
database write. This is useful when a logical storage operation updates
several keys: the batch prevents readers from observing only a subset of
that batch as applied by RocksDB.

The `sync` parameter controls whether the RocksDB write requests
synchronous WAL persistence. It should not be confused with AstraDB's
separate transaction WAL.

### 3.2 Serialization boundary

RocksDB stores byte arrays, while AstraDB's storage API is generic over
key and value types.

The storage package therefore uses serializer abstractions, including:

-   `KeySerializer<K>` for keys.
-   `ValueSerializer<V>` for values.
-   `VersionChainSerializer<V>` for a key's complete MVCC version chain.

The serializer boundary keeps the RocksDB adapter independent of a
single application-level key or value class. The exact encoding is
defined by the serializer implementations, not by RocksDB itself.

## 4. Persistent MVCC representation

`RocksDbMvccStore<K, V>` connects the generic MVCC model to RocksDB.

At a high level, one serialized key maps to one serialized
`VersionChain<V>`:

``` text
serialized key
     |
     v
RocksDB value = serialized version chain
                     |
                     +-- newest version
                     +-- earlier version
                     +-- earlier version
                     +-- ...
```

A version contains a `HybridTimestamp`, a value, and a tombstone marker.
A tombstone represents deletion as a version rather than simply erasing
all historical information.

This allows a read at an older timestamp to see a version that was valid
at that point, even if a later version or tombstone has since been
written.

### 4.1 Point reads

`get(key, timestamp)`:

1.  Validates the key and timestamp.
2.  Serializes the key.
3.  Loads the serialized version chain from RocksDB.
4.  Deserializes the chain.
5.  Asks the chain for the version visible at the supplied timestamp.
6.  Returns the visible value, or `null` when no value is visible or the
    visible version is a tombstone.

The visibility decision is made by the MVCC version-chain logic. RocksDB
is responsible for retrieving the persisted bytes.

### 4.2 Writes and deletes

`put(key, value, timestamp)` loads the existing chain, appends a new
value version, serializes the updated chain, and writes it back to
RocksDB.

`delete(key, timestamp)` follows the same pattern but appends a
tombstone version.

The implementation uses striped locks (256 lock stripes) to coordinate
operations for keys that map to the same stripe. A separate read/write
lock coordinates ordinary operations with full snapshot export and
restoration.

### 4.3 Scans

`scan(snapshotTimestamp)` iterates over the stored RocksDB entries. For
each entry, it deserializes the key and version chain, evaluates the
chain at the requested timestamp, and includes only visible non-deleted
values in the returned immutable map.

This implementation is a full storage scan. It should not be described
as an indexed relational scan or as a SQL query operator.

## 5. Atomic multi-key mutation

`RocksDbMvccStore.applyBatch(...)` applies a group of `PUT` and `DELETE`
operations at one `HybridTimestamp`.

The method:

1.  Validates the operation list and rejects an empty batch.
2.  Rejects duplicate keys in the same batch.
3.  Determines the lock stripes for all keys.
4.  Acquires those locks in sorted order.
5.  Loads each key's current version chain.
6.  Adds a value version or tombstone.
7.  Serializes each updated chain.
8.  Adds the resulting key/value updates to one RocksDB `WriteBatch`.
9.  Writes the batch to RocksDB.
10. Releases the locks.

Acquiring lock stripes in sorted order avoids inconsistent lock ordering
between concurrent batches. Duplicate keys are rejected because the
implementation represents the batch using one timestamp and does not
permit multiple versions of the same key in that one batch.

The atomicity described here is the atomic application of the RocksDB
batch. It is not, by itself, a complete description of SQL transaction
isolation or distributed commit.

## 6. WAL-backed persistence

`WalBackedRocksDbMvccStore<K, V>` composes the MVCC store with the WAL
and checkpoint facilities.

Its write path is WAL-first:

``` mermaid
sequenceDiagram
    participant Caller
    participant Backed as WalBackedRocksDbMvccStore
    participant WAL as WalManager
    participant MVCC as RocksDbMvccStore
    participant DB as RocksDB

    Caller->>Backed: applyBatch(operations, timestamp)
    Backed->>WAL: BEGIN
    Backed->>WAL: PUT / DELETE records
    Backed->>WAL: COMMIT (force)
    Backed->>MVCC: applyBatch(...)
    MVCC->>DB: one RocksDB WriteBatch
    Backed-->>Caller: return
```

For a batch, the current implementation:

1.  Validates and serializes the operation keys and values.
2.  Generates a `TransactionId`.
3.  Appends a `BEGIN` record.
4.  Appends a `PUT` or `DELETE` record for each operation.
5.  Appends a `COMMIT` record and forces it to stable storage.
6.  Applies the operations to the MVCC store using a RocksDB batch.

The public `put` and `delete` methods delegate to this batch path. The
wrapper's mutation methods are synchronized.

The WAL is the recovery record for a committed operation that may not
yet have reached RocksDB. The RocksDB batch is the materialized
persistent MVCC state used for normal reads.

### Important distinction

There are two different logs in this design:

-   AstraDB's `WalManager` writes the application-level transaction
    records described above.
-   RocksDB also has its own internal write-ahead logging and durability
    behavior.

They serve different layers and should not be treated as the same file
or protocol.

## 7. Recovery

When `WalBackedRocksDbMvccStore.open(...)` initializes the store, it:

1.  Opens the RocksDB-backed MVCC store.
2.  Opens the WAL manager.
3.  Creates the checkpoint store associated with the WAL path.
4.  Restores the latest checkpoint if one exists.
5.  Replays committed WAL transactions after the checkpoint's last
    included LSN.

Recovery groups records by transaction ID. Transactions without a commit
record are skipped, and transactions marked aborted are skipped. For
committed transactions, the implementation rebuilds a list of mutations
and applies them to the MVCC store.

The replay path checks whether an identical version at the same
timestamp is already present. This makes replay idempotent for an
already-applied matching version. A conflicting version at the same
timestamp is treated as an error rather than silently overwritten.

``` mermaid
flowchart TD
    A["Open WAL-backed store"] --> B["Restore checkpoint if present"]
    B --> C["Read WAL records after checkpoint LSN"]
    C --> D["Group records by transaction ID"]
    D --> E{"Committed and not aborted?"}
    E -- "No" --> F["Skip transaction"]
    E -- "Yes" --> G["Rebuild PUT / DELETE operations"]
    G --> H["Check for identical existing versions"]
    H --> I["Apply missing operations atomically"]
    F --> J["Store ready"]
    I --> J
```

The `WalRecovery` utility also exposes committed-operation filtering
from a WAL file. The integrated startup path in
`WalBackedRocksDbMvccStore` performs the replay and applies recovered
mutations to the MVCC store.

## 8. Checkpoints and snapshots

`RocksDbMvccStore` supports exporting and restoring the complete MVCC
state.

A snapshot export:

-   Acquires the snapshot write lock.
-   Reads all RocksDB entries.
-   Writes a format magic value and format version.
-   Writes the entry count.
-   Writes each key and value as length-prefixed byte arrays.
-   Preserves the serialized version chains, including historical
    versions and tombstones.

Restoration validates the snapshot structure, rejects duplicate
serialized keys and invalid or empty version chains, and then replaces
the RocksDB contents.

`WalBackedRocksDbMvccStore.createCheckpoint()` coordinates the
checkpoint process:

1.  Runs recovery so committed transactions not yet applied to RocksDB
    are included.
2.  Flushes the MVCC store and WAL.
3.  Finds the highest LSN currently present in the WAL.
4.  Exports the complete MVCC state.
5.  Persists a checkpoint containing the snapshot bytes and the last
    included LSN.

`WalCheckpointStore` writes the checkpoint to a temporary file, forces
the file contents, and replaces the previous checkpoint. The checkpoint
format includes a SHA-256 checksum and a format version. The WAL is
explicitly not truncated by the current checkpoint implementation.

This means checkpointing creates a recovery boundary, but WAL segment
rotation and log compaction are not currently implemented by this code
path.

## 9. Concurrency and consistency boundaries

The current storage implementation uses several mechanisms for local
concurrency:

-   Per-key striped locks for point operations.
-   Sorted acquisition of lock stripes for multi-key batches.
-   A read/write snapshot lock to prevent normal operations from
    overlapping snapshot export or restore.
-   Synchronized mutation and checkpoint methods in the WAL-backed
    wrapper.
-   A manager lock inside `WalManager` to serialize WAL append and
    lifecycle operations.

These mechanisms coordinate operations within the running process. They
should not be interpreted as distributed locking, Raft consensus, or a
complete serializable transaction manager.

The storage APIs accept explicit `HybridTimestamp` values. The caller is
responsible for supplying timestamps appropriate to the transaction and
visibility protocol. The storage layer's timestamp-based version
visibility is not, on its own, proof that the full database enforces
serializable isolation.

## 10. Current implementation boundaries

The source code establishes a working RocksDB-backed MVCC store and a
WAL-backed wrapper with checkpoint restore and committed-WAL replay. The
following distinctions are important when describing the system:

-   RocksDB provides embedded key-value persistence; it is not the SQL
    engine.
-   `RocksDbMvccStore` persists version chains and supports
    timestamp-based reads.
-   `WalBackedRocksDbMvccStore` records mutations in the application WAL
    before applying them to RocksDB.
-   Checkpoints preserve the full serialized MVCC state and a WAL LSN
    boundary.
-   The current checkpoint code does not truncate or compact the WAL.
-   The storage module's local locks do not provide distributed
    concurrency control.
-   Storage-level batch atomicity does not automatically establish
    end-to-end SQL transaction semantics.
-   Replication and distributed recovery are not provided by this
    storage module alone.

There are older module-level notes in `astra-storage/docs/mvcc.md` and
`astra-storage/docs/wal.md` that describe earlier implementation stages
and list persistence integration or checkpointing as out of scope. The
current source tree contains `RocksDbMvccStore`,
`WalBackedRocksDbMvccStore`, and checkpoint/recovery code, so those
older notes should be reviewed and updated to avoid contradicting the
implementation.

## 11. Relevant source files

  ------------------------------------------------------------------------------
File                                       What to inspect
  ------------------------------------------ -----------------------------------
`rocksdb/RocksDbStore.java`                Low-level RocksDB open, get, put,
delete, batch, flush and close

`rocksdb/RocksDbMvccStore.java`            Persistent version chains, scans,
batches, snapshot export and
restore

`rocksdb/WalBackedRocksDbMvccStore.java`   WAL-first writes, recovery, replay
and checkpoint creation

`rocksdb/KeySerializer.java`               Key serialization contract

`rocksdb/ValueSerializer.java`             Value serialization contract

`rocksdb/VersionChainSerializer.java`      Version-chain serialization

`wal/WalManager.java`                      WAL append, LSN assignment, read
and flush

`wal/WalRecovery.java`                     Committed transaction filtering

`wal/WalCheckpointStore.java`              Checkpoint file format, checksum
and persistence

`mvcc/VersionChain.java`                   Version ordering and
snapshot-visible lookup

`mvcc/VersionedValue.java`                 Value and tombstone representation
------------------------------------------------------------------------------

## 12. Tests to explore

The storage module includes focused tests for the RocksDB adapter, MVCC
primitives, WAL, and integrated recovery behavior. Useful starting
points include:

-   `RocksDbStoreTests`
-   `RocksDbMvccStoreTests`
-   `WalBackedRocksDbMvccStoreTests`
-   `WalIntegrationTest`
-   `WalMvccIntegrationTest`
-   `WalRecoveryTest`
-   `MvccIntegrationTest`

Run the storage module tests from the repository root:

``` powershell
.\mvnw.cmd -pl astra-storage -am test
```

To inspect the storage implementation while developing, start with the
low-level `RocksDbStore`, then follow the call path through
`RocksDbMvccStore`, and finally inspect the WAL-backed wrapper and its
recovery/checkpoint tests.
