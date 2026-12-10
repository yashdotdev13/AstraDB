package io.astradb.storage.rocksdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.astradb.common.time.HybridTimestamp;
import io.astradb.storage.mvcc.TransactionId;
import io.astradb.storage.wal.WalManager;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Integration tests for the WAL-backed RocksDB MVCC store. */
class WalBackedRocksDbMvccStoreTests {

  @TempDir Path tempDir;

  private static final String KEY = "test-key";

  private static HybridTimestamp timestamp(long physicalTime) {
    return new HybridTimestamp(physicalTime, 0);
  }

  private WalBackedRocksDbMvccStore<String, String> openStore() throws Exception {

    return WalBackedRocksDbMvccStore.open(
        tempDir.resolve("rocksdb"),
        tempDir.resolve("store.wal"),
        new StringKeySerializer(),
        new StringValueSerializer());
  }

  @Test
  void shouldPutAndGetValue() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "value-1", timestamp(1));

      assertEquals("value-1", store.get(KEY, timestamp(1)).orElseThrow());
    }
  }

  @Test
  void shouldReturnEmptyForMissingKey() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      assertTrue(store.get("missing-key", timestamp(1)).isEmpty());
    }
  }

  @Test
  void shouldRecoverCommittedValueAfterReopening() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "persisted-value", timestamp(1));
      store.flush();
    }

    try (WalBackedRocksDbMvccStore<String, String> reopenedStore = openStore()) {

      assertEquals("persisted-value", reopenedStore.get(KEY, timestamp(1)).orElseThrow());
    }
  }

  @Test
  void shouldRecoverMultipleMvccVersionsAfterReopening() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "version-1", timestamp(1));
      store.put(KEY, "version-2", timestamp(2));
      store.put(KEY, "version-3", timestamp(3));
      store.flush();
    }

    try (WalBackedRocksDbMvccStore<String, String> reopenedStore = openStore()) {

      assertEquals("version-1", reopenedStore.get(KEY, timestamp(1)).orElseThrow());
      assertEquals("version-2", reopenedStore.get(KEY, timestamp(2)).orElseThrow());
      assertEquals("version-3", reopenedStore.get(KEY, timestamp(3)).orElseThrow());
    }
  }

  @Test
  void shouldRecoverTombstoneAfterReopening() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "original-value", timestamp(1));
      store.delete(KEY, timestamp(2));
      store.flush();
    }

    try (WalBackedRocksDbMvccStore<String, String> reopenedStore = openStore()) {

      assertEquals("original-value", reopenedStore.get(KEY, timestamp(1)).orElseThrow());
      assertTrue(reopenedStore.get(KEY, timestamp(2)).isEmpty());
    }
  }

  @Test
  void shouldNotDuplicateVersionsDuringRepeatedRecovery() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "version-1", timestamp(1));
      store.put(KEY, "version-2", timestamp(2));
      store.flush();
    }

    // First reopen replays the WAL into the existing RocksDB database.
    try (WalBackedRocksDbMvccStore<String, String> firstReopen = openStore()) {

      assertEquals("version-2", firstReopen.get(KEY, timestamp(2)).orElseThrow());
      firstReopen.flush();
    }

    // Second reopen must not insert duplicate MVCC timestamps.
    try (WalBackedRocksDbMvccStore<String, String> secondReopen = openStore()) {

      assertEquals("version-1", secondReopen.get(KEY, timestamp(1)).orElseThrow());
      assertEquals("version-2", secondReopen.get(KEY, timestamp(2)).orElseThrow());
    }
  }

  @Test
  void shouldRecoverDeleteWithoutRestoringDeletedValue() throws Exception {

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(KEY, "value-1", timestamp(1));
      store.delete(KEY, timestamp(2));
      store.put(KEY, "value-3", timestamp(3));
      store.flush();
    }

    try (WalBackedRocksDbMvccStore<String, String> reopenedStore = openStore()) {

      assertEquals("value-1", reopenedStore.get(KEY, timestamp(1)).orElseThrow());
      assertTrue(reopenedStore.get(KEY, timestamp(2)).isEmpty());
      assertEquals("value-3", reopenedStore.get(KEY, timestamp(3)).orElseThrow());
      assertFalse(reopenedStore.get(KEY, timestamp(3)).isEmpty());
    }
  }

  @Test
  void shouldRecoverUnicodeKeysAndValues() throws Exception {

    String unicodeKey = "数据库-🔑";
    String unicodeValue = "AstraDB-数据存储-🚀";

    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {

      store.put(unicodeKey, unicodeValue, timestamp(1));
      store.flush();
    }

    try (WalBackedRocksDbMvccStore<String, String> reopenedStore = openStore()) {

      assertEquals(unicodeValue, reopenedStore.get(unicodeKey, timestamp(1)).orElseThrow());
    }
  }

  @Test
  void shouldScanAllVisibleEntries() throws Exception {
    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {
      store.put("name", "AstraDB", timestamp(1));
      store.put("language", "Java", timestamp(2));
      store.put("storage", "RocksDB", timestamp(3));

      assertEquals(
          Map.of(
              "name", "AstraDB",
              "language", "Java",
              "storage", "RocksDB"),
          store.scan(timestamp(10)));
    }
  }

  @Test
  void shouldRespectSnapshotVisibilityDuringScan() throws Exception {
    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {
      store.put("key-1", "v1", timestamp(1));
      store.put("key-1", "v2", timestamp(3));
      store.put("key-2", "value-2", timestamp(2));

      assertEquals(Map.of("key-1", "v1", "key-2", "value-2"), store.scan(timestamp(2)));

      assertEquals(Map.of("key-1", "v2", "key-2", "value-2"), store.scan(timestamp(5)));
    }
  }

  @Test
  void shouldExcludeDeletedEntriesDuringScan() throws Exception {
    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {
      store.put("active-key", "active-value", timestamp(1));
      store.put("deleted-key", "deleted-value", timestamp(2));
      store.delete("deleted-key", timestamp(3));

      assertEquals(
          Map.of(
              "active-key", "active-value",
              "deleted-key", "deleted-value"),
          store.scan(timestamp(2)));

      assertEquals(Map.of("active-key", "active-value"), store.scan(timestamp(4)));
    }
  }

  @Test
  void shouldReturnEmptyMapWhenScanningEmptyStore() throws Exception {
    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {
      assertTrue(store.scan(timestamp(1)).isEmpty());
    }
  }

  @Test
  void shouldRejectNullTimestampDuringScan() throws Exception {
    try (WalBackedRocksDbMvccStore<String, String> store = openStore()) {
      assertThrows(NullPointerException.class, () -> store.scan(null));
    }
  }

  @Test
  void shouldRecoverDurablyCommittedWalTransactionWhenRocksDbApplicationWasInterrupted()
      throws Exception {

    Path walPath = tempDir.resolve("store.wal");
    Path databasePath = tempDir.resolve("rocksdb");

    TransactionId transactionId = TransactionId.generate();
    HybridTimestamp commitTimestamp = timestamp(100);

    // Simulate a transaction whose WAL commit completed,
    // but whose RocksDB application never happened.
    try (WalManager walManager = new WalManager(walPath)) {
      walManager.begin(transactionId, commitTimestamp);
      walManager.put(
          transactionId,
          commitTimestamp,
          new StringKeySerializer().serialize(KEY),
          new StringValueSerializer().serialize("recovered-after-crash"));

      // COMMIT forces the WAL to stable storage.
      walManager.commit(transactionId, commitTimestamp);
    }

    // Opening the store must replay the committed transaction.
    try (WalBackedRocksDbMvccStore<String, String> reopenedStore =
        WalBackedRocksDbMvccStore.open(
            databasePath, walPath, new StringKeySerializer(), new StringValueSerializer())) {

      assertEquals("recovered-after-crash", reopenedStore.get(KEY, commitTimestamp).orElseThrow());
    }
  }

  @Test
  void shouldRecoverOnlyCommittedTransactionsFromMixedWal() throws Exception {

    Path walPath = tempDir.resolve("store.wal");
    Path databasePath = tempDir.resolve("rocksdb");

    TransactionId committedId = TransactionId.generate();
    TransactionId abortedId = TransactionId.generate();
    TransactionId incompleteId = TransactionId.generate();

    HybridTimestamp committedTimestamp = timestamp(100);
    HybridTimestamp abortedTimestamp = timestamp(200);
    HybridTimestamp incompleteTimestamp = timestamp(300);

    try (WalManager walManager = new WalManager(walPath)) {

      // Transaction 1: committed
      walManager.begin(committedId, committedTimestamp);
      walManager.put(
          committedId,
          committedTimestamp,
          new StringKeySerializer().serialize("committed-key"),
          new StringValueSerializer().serialize("committed-value"));
      walManager.commit(committedId, committedTimestamp);

      // Transaction 2: explicitly aborted
      walManager.begin(abortedId, abortedTimestamp);
      walManager.put(
          abortedId,
          abortedTimestamp,
          new StringKeySerializer().serialize("aborted-key"),
          new StringValueSerializer().serialize("aborted-value"));
      walManager.abort(abortedId, abortedTimestamp);

      // Transaction 3: incomplete — no COMMIT or ABORT record
      walManager.begin(incompleteId, incompleteTimestamp);
      walManager.put(
          incompleteId,
          incompleteTimestamp,
          new StringKeySerializer().serialize("incomplete-key"),
          new StringValueSerializer().serialize("incomplete-value"));
    }

    // Reopening must replay only the committed transaction.
    try (WalBackedRocksDbMvccStore<String, String> reopenedStore =
        WalBackedRocksDbMvccStore.open(
            databasePath, walPath, new StringKeySerializer(), new StringValueSerializer())) {

      assertEquals(
          "committed-value", reopenedStore.get("committed-key", committedTimestamp).orElseThrow());

      assertTrue(reopenedStore.get("aborted-key", abortedTimestamp).isEmpty());
      assertTrue(reopenedStore.get("incomplete-key", incompleteTimestamp).isEmpty());
    }
  }
}
