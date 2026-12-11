package io.astradb.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.astradb.common.time.HybridTimestamp;
import io.astradb.common.time.HybridTimestampOracle;
import io.astradb.common.time.TimestampOracle;
import io.astradb.storage.mvcc.SnapshotManager;
import io.astradb.storage.rocksdb.KeySerializer;
import io.astradb.storage.rocksdb.StringKeySerializer;
import io.astradb.storage.rocksdb.StringValueSerializer;
import io.astradb.storage.rocksdb.WalBackedRocksDbMvccStore;
import io.astradb.storage.rocksdb.WriteConflictException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Integration tests for transaction lifecycle management. */
class TransactionManagerTest {

  @TempDir Path tempDir;

  private WalBackedRocksDbMvccStore<String, String> store;
  private WalBackedRocksDbMvccStore<String, String> failureStore;
  private HybridTimestampOracle timestampOracle;
  private SnapshotManager snapshotManager;
  private TransactionManager<String, String> transactionManager;

  @BeforeEach
  void setUp() throws Exception {
    store =
        WalBackedRocksDbMvccStore.open(
            tempDir.resolve("rocksdb"),
            tempDir.resolve("store.wal"),
            new StringKeySerializer(),
            new StringValueSerializer());

    timestampOracle = new HybridTimestampOracle();
    snapshotManager = new SnapshotManager();
    transactionManager = new TransactionManager<>(store, timestampOracle, snapshotManager);
  }

  @AfterEach
  void tearDown() throws Exception {
    if (failureStore != null) {
      failureStore.close();
    }

    if (store != null) {
      store.close();
    }
  }

  @Test
  void shouldBeginTransactionAndRegisterSnapshot() {
    Transaction<String, String> transaction = transactionManager.begin();

    assertEquals(TransactionState.ACTIVE, transaction.getState());
    assertEquals(
        transaction.getId(), transactionManager.getTransaction(transaction.getId()).getId());
    assertEquals(1, snapshotManager.size());
    assertEquals(
        transaction.getReadTimestamp(),
        snapshotManager.get(transaction.getId()).orElseThrow().getTimestamp());
  }

  @Test
  void shouldReadItsOwnStagedWrites() {
    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("key", "value");

    assertEquals("value", transaction.get("key").orElseThrow());
    assertTrue(transaction.get("missing-key").isEmpty());
  }

  @Test
  void shouldUseLatestStagedMutationForSameKey() {
    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("key", "first-value");
    transaction.put("key", "second-value");

    assertEquals("second-value", transaction.get("key").orElseThrow());

    transaction.delete("key");

    assertTrue(transaction.get("key").isEmpty());
  }

  @Test
  void shouldPersistStagedWritesOnCommit() throws Exception {
    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("key", "committed-value");
    transactionManager.commit(transaction.getId());

    assertEquals(TransactionState.COMMITTED, transaction.getState());
    assertEquals("committed-value", store.get("key", timestampOracle.peek()).orElseThrow());
    assertEquals(0, snapshotManager.size());
    assertThrows(
        TransactionException.class, () -> transactionManager.getTransaction(transaction.getId()));
  }

  @Test
  void shouldDiscardStagedWritesOnRollback() throws Exception {
    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("key", "uncommitted-value");
    transactionManager.rollback(transaction.getId());

    assertEquals(TransactionState.ABORTED, transaction.getState());
    assertTrue(store.get("key", timestampOracle.peek()).isEmpty());
    assertEquals(0, snapshotManager.size());
  }

  @Test
  void shouldCommitEmptyTransaction() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.commit(transaction.getId());

    assertEquals(TransactionState.COMMITTED, transaction.getState());
    assertEquals(0, snapshotManager.size());
  }

  @Test
  void shouldRejectCommitAfterTransactionHasCompleted() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.commit(transaction.getId());

    assertThrows(TransactionException.class, () -> transactionManager.commit(transaction.getId()));
  }

  @Test
  void shouldRejectRollbackAfterTransactionHasCompleted() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.rollback(transaction.getId());

    assertThrows(
        TransactionException.class, () -> transactionManager.rollback(transaction.getId()));
  }

  @Test
  void shouldRejectMutationsAfterCommit() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.commit(transaction.getId());

    assertThrows(TransactionException.class, () -> transaction.put("key", "value"));
  }

  @Test
  void shouldRejectMutationsAfterRollback() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.rollback(transaction.getId());

    assertThrows(TransactionException.class, () -> transaction.put("key", "value"));
  }

  @Test
  void shouldPreservePreviouslyCommittedValuesWhenLaterTransactionRollsBack() throws Exception {
    Transaction<String, String> first = transactionManager.begin();
    first.put("key", "committed-value");
    transactionManager.commit(first.getId());

    Transaction<String, String> second = transactionManager.begin();
    second.put("key", "uncommitted-value");
    transactionManager.rollback(second.getId());

    assertEquals("committed-value", store.get("key", timestampOracle.peek()).orElseThrow());
    assertTrue(snapshotManager.isEmpty());
  }

  @Test
  void shouldAbortTransactionWhenCommitTimestampCannotBeGenerated() throws Exception {
    TimestampOracle failingOracle =
        new TimestampOracle() {
          private int callCount;

          @Override
          public HybridTimestamp now() {
            callCount++;

            if (callCount == 1) {
              return timestampOracle.now();
            }

            throw new IllegalStateException("Timestamp generation failed");
          }

          @Override
          public HybridTimestamp update(HybridTimestamp remoteTimestamp) {
            return timestampOracle.update(remoteTimestamp);
          }

          @Override
          public HybridTimestamp peek() {
            return timestampOracle.peek();
          }
        };

    TransactionManager<String, String> manager =
        new TransactionManager<>(store, failingOracle, snapshotManager);

    Transaction<String, String> transaction = manager.begin();
    transaction.put("key", "value");

    assertThrows(TransactionException.class, () -> manager.commit(transaction.getId()));

    assertEquals(TransactionState.ABORTED, transaction.getState());
    assertTrue(snapshotManager.isEmpty());
    assertTrue(store.get("key", timestampOracle.peek()).isEmpty());
  }

  @Test
  void shouldMarkTransactionInDoubtWhenStorageApplicationFails() throws Exception {
    KeySerializer<String> failingKeySerializer =
        new KeySerializer<>() {
          @Override
          public byte[] serialize(String key) {
            throw new IllegalStateException("Serialization failed");
          }

          @Override
          public String deserialize(byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
          }
        };

    failureStore =
        WalBackedRocksDbMvccStore.open(
            tempDir.resolve("failure-rocksdb"),
            tempDir.resolve("failure-store.wal"),
            failingKeySerializer,
            new StringValueSerializer());

    TransactionManager<String, String> manager =
        new TransactionManager<>(failureStore, timestampOracle, snapshotManager);

    Transaction<String, String> transaction = manager.begin();
    transaction.put("key", "value");

    assertThrows(TransactionException.class, () -> manager.commit(transaction.getId()));

    assertEquals(TransactionState.IN_DOUBT, transaction.getState());
    assertEquals(1, snapshotManager.size());
    assertEquals(transaction.getId(), manager.getTransaction(transaction.getId()).getId());
    assertThrows(TransactionException.class, () -> manager.rollback(transaction.getId()));

    assertThrows(TransactionException.class, () -> transaction.put("another-key", "another-value"));

    assertEquals(TransactionState.IN_DOUBT, transaction.getState());
    assertEquals(1, snapshotManager.size());
    assertEquals(transaction.getId(), manager.getTransaction(transaction.getId()).getId());
  }

  @Test
  void shouldReadFromItsOriginalSnapshotAfterAnotherTransactionCommits() throws Exception {
    store.put("key", "original-value", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();

    Transaction<String, String> second = transactionManager.begin();
    second.put("key", "updated-value");
    transactionManager.commit(second.getId());

    assertEquals("original-value", first.get("key").orElseThrow());

    Transaction<String, String> third = transactionManager.begin();
    assertEquals("updated-value", third.get("key").orElseThrow());

    transactionManager.rollback(first.getId());
    transactionManager.rollback(third.getId());
  }

  @Test
  void shouldPersistDeletesOnCommit() throws Exception {
    store.put("key", "existing-value", timestampOracle.now());

    Transaction<String, String> transaction = transactionManager.begin();

    assertEquals("existing-value", transaction.get("key").orElseThrow());

    transaction.delete("key");
    transactionManager.commit(transaction.getId());

    assertEquals(TransactionState.COMMITTED, transaction.getState());
    assertTrue(store.get("key", timestampOracle.peek()).isEmpty());
    assertEquals(0, snapshotManager.size());
  }

  @Test
  void shouldAllowOnlyOneConcurrentCommit() throws Exception {
    Transaction<String, String> transaction = transactionManager.begin();
    transaction.put("key", "value");

    CountDownLatch start = new CountDownLatch(1);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<Boolean> first =
          executor.submit(
              () -> {
                await(start);
                try {
                  transactionManager.commit(transaction.getId());
                  return true;
                } catch (TransactionException exception) {
                  return false;
                }
              });

      Future<Boolean> second =
          executor.submit(
              () -> {
                await(start);
                try {
                  transactionManager.commit(transaction.getId());
                  return true;
                } catch (TransactionException exception) {
                  return false;
                }
              });

      start.countDown();

      boolean firstSucceeded = first.get(5, TimeUnit.SECONDS);
      boolean secondSucceeded = second.get(5, TimeUnit.SECONDS);

      assertTrue(firstSucceeded ^ secondSucceeded);
    }

    assertEquals(TransactionState.COMMITTED, transaction.getState());
    assertEquals("value", store.get("key", timestampOracle.peek()).orElseThrow());
    assertTrue(snapshotManager.isEmpty());
  }

  @Test
  void shouldSerializeConcurrentCommitAndRollback() throws Exception {
    Transaction<String, String> transaction = transactionManager.begin();
    transaction.put("key", "value");

    CountDownLatch start = new CountDownLatch(1);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<?> commit =
          executor.submit(
              () -> {
                await(start);
                try {
                  transactionManager.commit(transaction.getId());
                } catch (TransactionException ignored) {
                  // Rollback may complete before commit acquires the transaction lock.
                }
              });

      Future<?> rollback =
          executor.submit(
              () -> {
                await(start);
                try {
                  transactionManager.rollback(transaction.getId());
                } catch (TransactionException ignored) {
                  // Commit may complete before rollback acquires the transaction lock.
                }
              });

      start.countDown();

      commit.get(5, TimeUnit.SECONDS);
      rollback.get(5, TimeUnit.SECONDS);
    }

    assertTrue(
        transaction.getState() == TransactionState.COMMITTED
            || transaction.getState() == TransactionState.ABORTED);

    assertTrue(snapshotManager.isEmpty());

    if (transaction.getState() == TransactionState.COMMITTED) {
      assertEquals("value", store.get("key", timestampOracle.peek()).orElseThrow());
    } else {
      assertTrue(store.get("key", timestampOracle.peek()).isEmpty());
    }
  }

  @Test
  void shouldRejectNullKeysAndValues() {
    Transaction<String, String> transaction = transactionManager.begin();

    assertThrows(NullPointerException.class, () -> transaction.put(null, "value"));
    assertThrows(NullPointerException.class, () -> transaction.put("key", null));
    assertThrows(NullPointerException.class, () -> transaction.get(null));
    assertThrows(NullPointerException.class, () -> transaction.delete(null));

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldRejectNullTransactionIds() {
    assertThrows(NullPointerException.class, () -> transactionManager.getTransaction(null));
    assertThrows(NullPointerException.class, () -> transactionManager.commit(null));
    assertThrows(NullPointerException.class, () -> transactionManager.rollback(null));
  }

  private void await(CountDownLatch latch) {
    try {
      if (!latch.await(5, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Timed out waiting to start concurrent operation");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Concurrent operation was interrupted", exception);
    }
  }

  @Test
  void shouldScanSnapshotVisibleEntries() throws Exception {
    store.put("user:1", "Alice", timestampOracle.now());
    store.put("user:2", "Bob", timestampOracle.now());
    store.put("user:3", "Charlie", timestampOracle.now());

    Transaction<String, String> transaction = transactionManager.begin();

    assertEquals(
        Map.of(
            "user:1", "Alice",
            "user:2", "Bob",
            "user:3", "Charlie"),
        transaction.scan());

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldIncludePendingWritesInScan() throws Exception {
    store.put("user:1", "Alice", timestampOracle.now());

    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("user:1", "Alicia");
    transaction.put("user:2", "Bob");

    assertEquals(
        Map.of(
            "user:1", "Alicia",
            "user:2", "Bob"),
        transaction.scan());

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldExcludePendingDeletesFromScan() throws Exception {
    store.put("user:1", "Alice", timestampOracle.now());
    store.put("user:2", "Bob", timestampOracle.now());
    store.put("user:3", "Charlie", timestampOracle.now());

    Transaction<String, String> transaction = transactionManager.begin();

    transaction.delete("user:2");

    assertEquals(
        Map.of(
            "user:1", "Alice",
            "user:3", "Charlie"),
        transaction.scan());

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldUseLatestPendingMutationDuringScan() throws Exception {
    store.put("user:1", "Alice", timestampOracle.now());

    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("user:1", "Alicia");
    transaction.put("user:1", "Alex");

    assertEquals(Map.of("user:1", "Alex"), transaction.scan());

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldRejectScanAfterCommit() {
    Transaction<String, String> transaction = transactionManager.begin();

    transactionManager.commit(transaction.getId());

    assertThrows(TransactionException.class, transaction::scan);
  }

  @Test
  void shouldReturnImmutableScanResult() throws Exception {
    Transaction<String, String> transaction = transactionManager.begin();

    transaction.put("user:1", "Alice");

    Map<String, String> result = transaction.scan();

    assertThrows(UnsupportedOperationException.class, () -> result.put("user:2", "Bob"));

    transactionManager.rollback(transaction.getId());
  }

  @Test
  void shouldRejectStaleWriteWhenAnotherTransactionCommitsFirst() throws Exception {
    store.put("account-1", "100", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();
    Transaction<String, String> second = transactionManager.begin();

    first.put("account-1", "200");
    second.put("account-1", "300");

    transactionManager.commit(first.getId());

    TransactionException exception =
        assertThrows(TransactionException.class, () -> transactionManager.commit(second.getId()));

    assertTrue(exception.getCause() instanceof WriteConflictException);

    assertEquals(TransactionState.COMMITTED, first.getState());
    assertEquals(TransactionState.ABORTED, second.getState());

    assertEquals("200", store.get("account-1", timestampOracle.peek()).orElseThrow());

    assertTrue(snapshotManager.isEmpty());
  }

  @Test
  void shouldRejectStaleDeleteWhenAnotherTransactionCommitsFirst() throws Exception {
    store.put("account-1", "100", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();
    Transaction<String, String> second = transactionManager.begin();

    first.put("account-1", "200");
    second.delete("account-1");

    transactionManager.commit(first.getId());

    TransactionException exception =
        assertThrows(TransactionException.class, () -> transactionManager.commit(second.getId()));

    assertTrue(exception.getCause() instanceof WriteConflictException);

    assertEquals(TransactionState.COMMITTED, first.getState());
    assertEquals(TransactionState.ABORTED, second.getState());

    assertEquals("200", store.get("account-1", timestampOracle.peek()).orElseThrow());

    assertTrue(snapshotManager.isEmpty());
  }

  @Test
  void shouldAllowConcurrentTransactionsToUpdateDifferentKeys() throws Exception {
    store.put("account-1", "100", timestampOracle.now());
    store.put("account-2", "200", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();
    Transaction<String, String> second = transactionManager.begin();

    first.put("account-1", "150");
    second.put("account-2", "250");

    transactionManager.commit(first.getId());
    transactionManager.commit(second.getId());

    assertEquals(TransactionState.COMMITTED, first.getState());
    assertEquals(TransactionState.COMMITTED, second.getState());

    assertEquals("150", store.get("account-1", timestampOracle.peek()).orElseThrow());
    assertEquals("250", store.get("account-2", timestampOracle.peek()).orElseThrow());

    assertTrue(snapshotManager.isEmpty());
  }

  @Test
  void shouldAllowOnlyOneConcurrentTransactionToUpdateSameKey() throws Exception {
    store.put("account-1", "100", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();
    Transaction<String, String> second = transactionManager.begin();

    first.put("account-1", "200");
    second.put("account-1", "300");

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);

    ExecutorService executor = Executors.newFixedThreadPool(2);

    try {
      Future<Boolean> firstResult =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();

                try {
                  transactionManager.commit(first.getId());
                  return true;
                } catch (TransactionException exception) {
                  assertTrue(exception.getCause() instanceof WriteConflictException);
                  return false;
                }
              });

      Future<Boolean> secondResult =
          executor.submit(
              () -> {
                ready.countDown();
                start.await();

                try {
                  transactionManager.commit(second.getId());
                  return true;
                } catch (TransactionException exception) {
                  assertTrue(exception.getCause() instanceof WriteConflictException);
                  return false;
                }
              });

      assertTrue(ready.await(5, TimeUnit.SECONDS));
      start.countDown();

      boolean firstCommitted = firstResult.get(10, TimeUnit.SECONDS);
      boolean secondCommitted = secondResult.get(10, TimeUnit.SECONDS);

      assertTrue(firstCommitted ^ secondCommitted);

      assertTrue(
          first.getState() == TransactionState.COMMITTED
              || first.getState() == TransactionState.ABORTED);

      assertTrue(
          second.getState() == TransactionState.COMMITTED
              || second.getState() == TransactionState.ABORTED);

      String finalValue = store.get("account-1", timestampOracle.peek()).orElseThrow();

      assertTrue(finalValue.equals("200") || finalValue.equals("300"));
      assertTrue(snapshotManager.isEmpty());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void shouldProvideRepeatableReadsWithinTransaction() throws Exception {
    store.put("key", "original-value", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();

    assertEquals("original-value", first.get("key").orElseThrow());

    Transaction<String, String> second = transactionManager.begin();
    second.put("key", "updated-value");
    transactionManager.commit(second.getId());

    assertEquals("original-value", first.get("key").orElseThrow());

    transactionManager.rollback(first.getId());
  }

  @Test
  void shouldNotSeeNewlyInsertedKeysInRepeatedScan() throws Exception {
    store.put("key-1", "value-1", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();

    assertEquals(1, first.scan().size());
    assertFalse(first.scan().containsKey("key-2"));

    Transaction<String, String> second = transactionManager.begin();
    second.put("key-2", "value-2");
    transactionManager.commit(second.getId());

    Map<String, String> firstScanAfterCommit = first.scan();

    assertEquals(1, firstScanAfterCommit.size());
    assertTrue(firstScanAfterCommit.containsKey("key-1"));
    assertFalse(firstScanAfterCommit.containsKey("key-2"));

    transactionManager.rollback(first.getId());
  }

  @Test
  void shouldPreserveSnapshotVisibilityAfterUpdateAndDelete() throws Exception {
    store.put("key", "original-value", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();

    assertEquals("original-value", first.get("key").orElseThrow());

    Transaction<String, String> second = transactionManager.begin();
    second.put("key", "updated-value");
    transactionManager.commit(second.getId());

    Transaction<String, String> third = transactionManager.begin();
    third.delete("key");
    transactionManager.commit(third.getId());

    // The original transaction must still see its original snapshot.
    assertEquals("original-value", first.get("key").orElseThrow());

    // A new transaction must see the deletion.
    Transaction<String, String> fourth = transactionManager.begin();
    assertTrue(fourth.get("key").isEmpty());

    transactionManager.rollback(first.getId());
    transactionManager.rollback(fourth.getId());
  }

  @Test
  void shouldAllowWriteSkewAcrossDifferentKeys() throws Exception {
    store.put("doctor-A", "ON", timestampOracle.now());
    store.put("doctor-B", "ON", timestampOracle.now());

    Transaction<String, String> first = transactionManager.begin();
    Transaction<String, String> second = transactionManager.begin();

    assertEquals("ON", first.get("doctor-A").orElseThrow());
    assertEquals("ON", first.get("doctor-B").orElseThrow());

    assertEquals("ON", second.get("doctor-A").orElseThrow());
    assertEquals("ON", second.get("doctor-B").orElseThrow());

    first.put("doctor-A", "OFF");
    second.put("doctor-B", "OFF");

    transactionManager.commit(first.getId());
    transactionManager.commit(second.getId());

    assertEquals("OFF", store.get("doctor-A", timestampOracle.now()).orElseThrow());
    assertEquals("OFF", store.get("doctor-B", timestampOracle.now()).orElseThrow());
  }

  @Test
  void shouldResolveInDoubtTransactionWhenWalCommitIsDurable() throws Exception {
    AtomicInteger serializationCount = new AtomicInteger();

    KeySerializer<String> failingKeySerializer =
        new KeySerializer<>() {
          @Override
          public byte[] serialize(String key) {
            int invocation = serializationCount.incrementAndGet();

            // 1: Write-conflict validation
            // 2: WAL mutation serialization
            // 3: RocksDB batch preparation, after durable WAL COMMIT
            if (invocation == 3) {
              throw new IllegalStateException(
                  "Simulated RocksDB application failure after WAL commit");
            }

            return key.getBytes(StandardCharsets.UTF_8);
          }

          @Override
          public String deserialize(byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
          }
        };

    failureStore =
        WalBackedRocksDbMvccStore.open(
            tempDir.resolve("failure-rocksdb"),
            tempDir.resolve("failure-store.wal"),
            failingKeySerializer,
            new StringValueSerializer());

    TransactionManager<String, String> manager =
        new TransactionManager<>(failureStore, timestampOracle, snapshotManager);

    Transaction<String, String> transaction = manager.begin();
    transaction.put("key", "value");

    // The WAL COMMIT succeeds, but applying the batch to RocksDB fails.
    assertThrows(TransactionException.class, () -> manager.commit(transaction.getId()));

    assertEquals(3, serializationCount.get());

    // The outcome must remain uncertain until recovery resolves it.
    assertEquals(TransactionState.IN_DOUBT, transaction.getState());
    assertEquals(1, snapshotManager.size());
    assertEquals(transaction.getId(), manager.getTransaction(transaction.getId()).getId());

    // An IN_DOUBT transaction cannot be rolled back or modified.
    assertThrows(TransactionException.class, () -> manager.rollback(transaction.getId()));

    assertThrows(TransactionException.class, () -> transaction.put("another-key", "another-value"));

    // Recover from the durable WAL COMMIT and replay the missing RocksDB write.
    manager.resolveInDoubt(transaction.getId());

    assertEquals(TransactionState.COMMITTED, transaction.getState());

    // Verify the committed value is now visible.
    assertEquals("value", failureStore.get("key", timestampOracle.peek()).orElseThrow());

    // Resolution must release the snapshot and remove the active transaction.
    assertTrue(snapshotManager.isEmpty());

    assertThrows(TransactionException.class, () -> manager.getTransaction(transaction.getId()));
  }
}
