# Write-Ahead Log (WAL)

## 1. Purpose

AstraDB's write-ahead log records storage mutations before those
mutations are applied to the RocksDB-backed MVCC store.

The WAL provides a durable transaction history that the storage layer
can inspect during startup recovery. In the current implementation, a
transaction is considered eligible for replay when its WAL records
include a `COMMIT` record and do not include an `ABORT` record.

The WAL is part of `astra-storage`. It is not the same as RocksDB's
internal WAL, and it is not a distributed consensus log.

## 2. WAL components

The implementation is split into focused classes in
`io.astradb.storage.wal`:

  -----------------------------------------------------------------------
Class                               Responsibility
  ----------------------------------- -----------------------------------
`WalManager`                        Public coordination API for
appending, reading, flushing and
closing the WAL

`WalWriter`                         Appends serialized records to the
WAL file and optionally forces them

`WalReader`                         Reads length-prefixed records
sequentially

`WalRecordSerializer`               Encodes and decodes the versioned
binary record format

`WalRecord`                         Immutable representation of one log
record

`WalRecordType`                     Defines `BEGIN`, `PUT`, `DELETE`,
`COMMIT` and `ABORT`

`LogSequenceNumber`                 Represents the monotonically
increasing record position

`WalRecovery`                       Filters WAL records to return
operations belonging to committed
transactions

`WalCheckpoint`                     Holds a snapshot and the last WAL
sequence number included in it

`WalCheckpointStore`                Persists and validates checkpoint
files
  -----------------------------------------------------------------------

The integrated storage path is coordinated by
`WalBackedRocksDbMvccStore`, which combines the WAL with
`RocksDbMvccStore`.

## 3. Transaction record model

A WAL transaction uses these record types:

Record     Meaning                           Payload
  ---------- --------------------------------- ----------------------
`BEGIN`    Starts a transaction              No key/value payload
`PUT`      Inserts or updates a key          Key and value bytes
`DELETE`   Deletes a key                     Key bytes
`COMMIT`   Marks the transaction committed   No key/value payload
`ABORT`    Marks the transaction aborted     No key/value payload

Every record also contains:

-   A `LogSequenceNumber` (LSN).
-   A `TransactionId`.
-   A `WalRecordType`.
-   A `HybridTimestamp`.

`WalRecord` is immutable. It defensively copies key and value byte
arrays when the record is constructed and when those arrays are returned
by its getters. It also validates which payload fields are allowed for
each record type.

A simple transaction might look like this:

``` text
LSN  Transaction ID  Type     Key      Value
---  --------------  -------  -------  --------
1    T1              BEGIN
2    T1              PUT      user:7   <bytes>
3    T1              DELETE   user:8
4    T1              COMMIT
```

This is an illustrative example of the record sequence, not a literal
WAL dump.

## 4. Log Sequence Numbers

`LogSequenceNumber` wraps a non-negative `long` and implements
comparison, equality and hashing.

The writer assigns increasing LSNs as records are appended. When a
writer opens an existing WAL file, it reads the last record and resumes
from the next LSN. A new or empty WAL starts at LSN 1.

LSNs establish the order of records in one WAL file. They are also used
by checkpoints to identify which WAL records are already represented by
a persisted snapshot.

An LSN is not a transaction ID and does not, by itself, indicate whether
a transaction committed.

## 5. On-disk record format

`WalWriter` writes records sequentially to an append-only file. Each
serialized record is preceded by a four-byte integer containing the
serialized record length:

``` text
+----------------------+---------------------------+
| 4-byte record length | Serialized WAL record     |
+----------------------+---------------------------+
| 4-byte record length | Serialized WAL record     |
+----------------------+---------------------------+
| ...                  | ...                       |
+----------------------+---------------------------+
```

The serialized record uses a versioned binary format. Its payload
contains:

1.  A magic number.
2.  A format version.
3.  The LSN.
4.  The transaction UUID.
5.  The record type ordinal.
6.  The physical and logical parts of the `HybridTimestamp`.
7.  Length-prefixed key bytes, if present.
8.  Length-prefixed value bytes, if present.
9.  A CRC32 checksum appended after the payload.

The serializer currently uses format version `1`. It validates the magic
number, version, record type, payload lengths, checksum, and absence of
unexpected trailing bytes during deserialization.

The serializer limits an individual key or value payload to 64 MiB.
`WalReader` separately limits a serialized record to 128 MiB.

These format details are implementation details. If the binary format
changes, the format version and compatibility behavior need deliberate
handling.

## 6. Append and durability path

`WalManager` exposes methods for the transaction record types:

-   `begin(...)`
-   `put(...)`
-   `delete(...)`
-   `commit(...)`
-   `abort(...)`

All of them delegate to `append(...)`, which uses a manager lock to
coordinate access to the writer and update the next LSN.

`WalWriter.append(...)`:

1.  Acquires its write lock.
2.  Checks that the writer is open.
3.  Assigns the next LSN.
4.  Constructs and serializes the record.
5.  Writes the record length.
6.  Writes the serialized record bytes.
7.  Calls `FileChannel.force(true)` when the caller requested a force.
8.  Advances the next LSN.

`WalManager.commit(...)` requests a force. `WalManager.abort(...)` also
requests a force. `begin`, `put` and `delete` do not individually force
the file through these convenience methods.

`flush()` forces previously written WAL data. Closing the writer also
forces the channel before closing it.

### WAL-first mutation in AstraDB

`WalBackedRocksDbMvccStore.applyBatch(...)` uses the WAL before the
RocksDB mutation:

``` mermaid
sequenceDiagram
    participant Caller
    participant Backed as WalBackedRocksDbMvccStore
    participant WAL as WalManager / WalWriter
    participant MVCC as RocksDbMvccStore
    participant DB as RocksDB

    Caller->>Backed: applyBatch(operations, timestamp)
    Backed->>WAL: BEGIN
    loop Each mutation
        Backed->>WAL: PUT or DELETE
    end
    Backed->>WAL: COMMIT + force
    Backed->>MVCC: applyBatch(...)
    MVCC->>DB: RocksDB WriteBatch
    Backed-->>Caller: return
```

The key durability idea is that a committed transaction is recorded in
the application WAL before the corresponding batch is applied to
RocksDB. If the process stops after the WAL commit but before the
RocksDB batch is applied, startup recovery can replay the committed
transaction.

This describes the intended ordering implemented by the wrapper. It does
not mean every possible storage failure or hardware failure has been
exhaustively proven safe.

## 7. Reading the WAL

`WalReader` reads records sequentially from a WAL file.

For each record, it:

1.  Reads the four-byte length prefix.
2.  Validates that the length is positive and no larger than the
    configured maximum.
3.  Reads exactly that many bytes.
4.  Passes the bytes to `WalRecordSerializer`.
5.  Returns the reconstructed record.

The reader distinguishes a clean end-of-file from a truncated length
prefix or truncated record. Truncated or malformed data results in an
`IOException`; it is not silently treated as a valid end of log.

`WalManager.readAll()` opens a reader and returns all records as an
immutable list. `readAllAfter(checkpointLsn)` filters this list to
records whose LSN is greater than the supplied checkpoint LSN.

## 8. Recovery semantics

`WalRecovery.recover(...)` reads the WAL, optionally filters out records
at or before a checkpoint LSN, and groups the remaining records by
transaction ID.

It tracks transactions that have a `COMMIT` record and transactions that
have an `ABORT` record. It returns only the non-terminal operation
records (`BEGIN`, `PUT`, `DELETE`) for transactions that are committed
and not aborted. The returned list preserves WAL order.

The integrated recovery logic in `WalBackedRocksDbMvccStore` follows the
same committed/not-aborted rule, then reconstructs the mutations and
applies them to the MVCC store.

``` mermaid
flowchart TD
    A["Read WAL records"] --> B["Filter records after checkpoint LSN"]
    B --> C["Group records by transaction ID"]
    C --> D{"Has COMMIT?"}
    D -- "No" --> E["Ignore incomplete transaction"]
    D -- "Yes" --> F{"Has ABORT?"}
    F -- "Yes" --> E
    F -- "No" --> G["Keep transaction operations"]
    G --> H["Apply during integrated recovery"]
```

The recovery path in `WalBackedRocksDbMvccStore` also checks for an
existing version with the same timestamp. If the matching value or
tombstone is already present, it skips that operation. If a conflicting
version exists at that timestamp, recovery fails rather than silently
replacing it.

### Important recovery boundary

A WAL commit record is the marker used by this implementation to decide
whether a transaction is replayable. The WAL recovery code does not, by
itself, implement a complete SQL transaction manager, distributed commit
protocol, or Raft replication protocol.

## 9. Checkpoint integration

A `WalCheckpoint` contains:

-   The last included LSN.
-   The serialized MVCC snapshot bytes.

`WalCheckpointStore` persists this data in a separate checkpoint file.
The checkpoint file contains a magic number, format version, LSN,
snapshot length, snapshot bytes, and SHA-256 checksum.

When saving, the checkpoint store:

1.  Rejects a checkpoint older than the existing checkpoint.
2.  Serializes the checkpoint and computes its checksum.
3.  Writes it to a temporary file.
4.  Forces the temporary file.
5.  Replaces the previous checkpoint, using an atomic move when
    supported by the filesystem.

When loading, it validates the checksum, magic number, format version,
LSN, snapshot length and trailing data.

`WalBackedRocksDbMvccStore.createCheckpoint()` first runs recovery,
flushes the MVCC store and WAL, determines the highest LSN in the WAL,
exports the MVCC snapshot, and saves the snapshot together with that
LSN.

The current implementation explicitly does **not** truncate the WAL
after checkpoint creation. The checkpoint gives recovery a starting
boundary, but WAL rotation and compaction are not implemented by this
code path.

## 10. Concurrency and lifecycle

The WAL classes use locks to coordinate operations within one process:

-   `WalWriter` uses a write lock around append, flush, LSN access and
    close.
-   `WalManager` uses a manager lock around append, flush, LSN access
    and close.
-   `WalBackedRocksDbMvccStore` synchronizes its mutation, flush,
    checkpoint and close methods.

`WalReader` opens a separate read channel. The manager checks that it is
open before reading or appending.

These locks protect local object access. They do not provide
cross-process file coordination, distributed consensus, or replication.

## 11. Failure scenarios to understand

  -----------------------------------------------------------------------
Failure point                       What the implementation is designed
to do
  ----------------------------------- -----------------------------------
Process stops before a transaction  Recovery excludes the incomplete
gets a `COMMIT` record              transaction

Transaction has an `ABORT` record   Recovery excludes it

`COMMIT` is forced, but RocksDB     Integrated startup recovery can
batch has not yet been applied      replay the committed WAL operations

RocksDB batch was applied before a  Replay checks for identical
later restart                       versions and skips already-applied
operations

WAL record is truncated or checksum WAL reading reports an I/O or
validation fails                    deserialization error

Checkpoint checksum or format       Checkpoint loading reports an error
validation fails                    rather than accepting invalid
snapshot data
  -----------------------------------------------------------------------

This table describes the code paths and their intended behavior. It is
not a substitute for fault-injection testing across operating systems,
filesystems, process crashes and hardware failures.

## 12. Source files to inspect

  ------------------------------------------------------------------------------
File                                       Start here to understand
  ------------------------------------------ -----------------------------------
`wal/WalManager.java`                      Public API, append coordination,
LSN management

`wal/WalWriter.java`                       Append-only file writes and force
behavior

`wal/WalReader.java`                       Length-prefixed sequential reads
and truncation detection

`wal/WalRecordSerializer.java`             Binary record encoding, versioning
and CRC32

`wal/WalRecord.java`                       Record invariants and immutable
payload handling

`wal/WalRecordType.java`                   Supported record types

`wal/LogSequenceNumber.java`               WAL ordering

`wal/WalRecovery.java`                     Filtering committed transactions

`wal/WalCheckpoint.java`                   Checkpoint data model

`wal/WalCheckpointStore.java`              Checkpoint persistence and SHA-256
validation

`rocksdb/WalBackedRocksDbMvccStore.java`   End-to-end WAL-first writes, replay
and checkpoint integration
  ------------------------------------------------------------------------------

## 13. Development and test commands

Run the storage module tests from the repository root:

``` powershell
.\mvnw.cmd -pl astra-storage -am test
```

For a focused investigation, search the storage module's test sources
for `WalWriter`, `WalReader`, `WalRecordSerializer`, `WalRecovery`,
`WalCheckpointStore`, and `WalBackedRocksDbMvccStore`.

When changing the WAL format or recovery behavior, test at least:

-   LSN assignment across appends and reopening an existing WAL.
-   Round-trip serialization for every record type.
-   Invalid magic number, unsupported version and checksum mismatch.
-   Truncated length prefixes and truncated record payloads.
-   Incomplete, committed and aborted transactions.
-   Recovery after a checkpoint LSN.
-   Replaying a transaction that has already been applied.
-   Checkpoint checksum validation and restoration.

## 14. Summary

AstraDB's WAL is an append-only, length-prefixed binary log. Each record
carries a transaction ID, LSN, type and hybrid timestamp, with CRC32
validation. `WalManager` coordinates the writer and reader, while
`WalBackedRocksDbMvccStore` uses the log as the durable transaction
record before applying mutations to RocksDB.

Recovery replays committed, non-aborted operations after the latest
checkpoint boundary. Checkpoints persist a complete MVCC snapshot and
its last included LSN. The WAL is not currently truncated after
checkpointing, and the WAL subsystem is a local storage mechanism rather
than a distributed consensus log.
