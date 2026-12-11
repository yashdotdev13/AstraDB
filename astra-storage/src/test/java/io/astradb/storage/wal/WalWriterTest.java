package io.astradb.storage.wal;

import static org.junit.jupiter.api.Assertions.*;

import io.astradb.common.time.HybridTimestamp;
import io.astradb.storage.mvcc.TransactionId;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WalWriterTest {

  @TempDir Path tempDir;

  private Path walPath;
  private WalRecordSerializer serializer;
  private TransactionId transactionId;
  private HybridTimestamp timestamp;

  @BeforeEach
  void setUp() {
    walPath = tempDir.resolve("test.wal");
    serializer = new WalRecordSerializer();
    transactionId = TransactionId.generate();
    timestamp = new HybridTimestamp(1000L, 0L);
  }

  @Test
  void shouldCreateWalFile() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      assertTrue(Files.exists(walPath));
    }
  }

  @Test
  void shouldAppendRecordsSequentially() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      LogSequenceNumber first =
          writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, false);

      LogSequenceNumber second =
          writer.append(transactionId, WalRecordType.COMMIT, timestamp, null, null, false);

      assertEquals(1L, first.getValue());
      assertEquals(2L, second.getValue());
    }
  }

  @Test
  void shouldAppendPutRecord() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      LogSequenceNumber lsn =
          writer.append(
              transactionId,
              WalRecordType.PUT,
              timestamp,
              "key".getBytes(),
              "value".getBytes(),
              true);

      assertEquals(1L, lsn.getValue());
      assertTrue(Files.size(walPath) > 0);
    }
  }

  @Test
  void shouldAppendDeleteRecord() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      LogSequenceNumber lsn =
          writer.append(
              transactionId, WalRecordType.DELETE, timestamp, "key".getBytes(), null, true);

      assertEquals(1L, lsn.getValue());
    }
  }

  @Test
  void shouldFlushSuccessfully() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, false);

      assertDoesNotThrow(writer::flush);
    }
  }

  @Test
  void shouldRejectAppendAfterClose() throws IOException {
    WalWriter writer = new WalWriter(walPath, serializer);
    writer.close();

    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, false));
  }

  @Test
  void shouldCloseSuccessfullyMultipleTimes() throws IOException {
    WalWriter writer = new WalWriter(walPath, serializer);

    writer.close();

    assertDoesNotThrow(writer::close);
  }

  @Test
  void shouldRejectNullTransactionId() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      assertThrows(
          NullPointerException.class,
          () -> writer.append(null, WalRecordType.BEGIN, timestamp, null, null, false));
    }
  }

  @Test
  void shouldRejectNullRecordType() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      assertThrows(
          NullPointerException.class,
          () -> writer.append(transactionId, null, timestamp, null, null, false));
    }
  }

  @Test
  void shouldRejectNullTimestamp() throws IOException {
    try (WalWriter writer = new WalWriter(walPath, serializer)) {
      assertThrows(
          NullPointerException.class,
          () -> writer.append(transactionId, WalRecordType.BEGIN, null, null, null, false));
    }
  }

  @Test
  void shouldPoisonWriterWhenPhysicalWriteFails() throws IOException {
    FileChannel fileChannel =
        FileChannel.open(
            walPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND);

    // The first write stores the record length. The second write fails while writing
    // the serialized record, simulating a torn WAL record.
    FailingWalChannel failingChannel = new FailingWalChannel(fileChannel, 2, 0);
    WalWriter writer = new WalWriter(walPath, serializer, failingChannel);

    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, false));

    assertEquals(1L, writer.getNextLsn().getValue());

    // A poisoned writer must reject further normal appends.
    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.COMMIT, timestamp, null, null, false));

    // Recovery force is permitted even when the writer is poisoned.
    assertDoesNotThrow(writer::forceForRecovery);
    assertDoesNotThrow(writer::closeAfterRecoveryForce);
  }

  @Test
  void shouldPoisonWriterWhenAppendForceFails() throws IOException {
    FileChannel fileChannel =
        FileChannel.open(
            walPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND);

    // The record is written, but its requested durability force fails.
    FailingWalChannel failingChannel = new FailingWalChannel(fileChannel, 0, 1);
    WalWriter writer = new WalWriter(walPath, serializer, failingChannel);

    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, true));

    // The failed append must not advance the in-memory LSN.
    assertEquals(1L, writer.getNextLsn().getValue());

    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.COMMIT, timestamp, null, null, false));

    // The injected force failure happens only once. Recovery force should now succeed.
    assertDoesNotThrow(writer::forceForRecovery);
    assertDoesNotThrow(writer::closeAfterRecoveryForce);

    // The complete record is present in the WAL despite the original force failure.
    try (WalReader reader = new WalReader(walPath, serializer)) {
      WalRecord recovered = reader.readNext();

      assertNotNull(recovered);
      assertEquals(WalRecordType.BEGIN, recovered.getType());
      assertEquals(transactionId, recovered.getTransactionId());
      assertNull(reader.readNext());
    }
  }

  @Test
  void shouldPoisonWriterWhenFlushForceFails() throws IOException {
    FileChannel fileChannel =
        FileChannel.open(
            walPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND);

    FailingWalChannel failingChannel = new FailingWalChannel(fileChannel, 0, 1);
    WalWriter writer = new WalWriter(walPath, serializer, failingChannel);

    writer.append(transactionId, WalRecordType.BEGIN, timestamp, null, null, false);

    assertThrows(IOException.class, writer::flush);

    assertThrows(
        IOException.class,
        () -> writer.append(transactionId, WalRecordType.COMMIT, timestamp, null, null, false));

    assertDoesNotThrow(writer::forceForRecovery);
    assertDoesNotThrow(writer::closeAfterRecoveryForce);
  }

  /** Delegates to a real file channel while injecting a configured write or force failure. */
  private static final class FailingWalChannel implements WalChannel {

    private final FileChannel delegate;
    private final int failOnWriteCall;
    private int writeCalls;
    private int remainingForceFailures;

    private FailingWalChannel(FileChannel delegate, int failOnWriteCall, int forceFailures) {
      this.delegate = delegate;
      this.failOnWriteCall = failOnWriteCall;
      this.remainingForceFailures = forceFailures;
    }

    @Override
    public int write(ByteBuffer buffer) throws IOException {
      writeCalls++;

      if (failOnWriteCall > 0 && writeCalls == failOnWriteCall) {
        throw new IOException("Injected WAL write failure");
      }

      return delegate.write(buffer);
    }

    @Override
    public void force(boolean metadata) throws IOException {
      if (remainingForceFailures > 0) {
        remainingForceFailures--;
        throw new IOException("Injected WAL force failure");
      }

      delegate.force(metadata);
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }
  }
}
