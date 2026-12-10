package io.astradb.storage.wal;

import io.astradb.storage.mvcc.TransactionId;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Recovers committed transactions from the write-ahead log.
 *
 * <p>Incomplete and aborted transactions are excluded from recovery.
 */
public final class WalRecovery {

  private final WalRecordSerializer serializer;

  public WalRecovery() {
    this.serializer = new WalRecordSerializer();
  }

  /**
   * Recovers all committed operations from the WAL.
   *
   * @param walPath path to the WAL file
   * @return immutable list of recovered records in WAL order
   * @throws IOException if reading or deserializing the WAL fails
   */
  public List<WalRecord> recover(Path walPath) throws IOException {
    return recover(walPath, LogSequenceNumber.of(0));
  }

  /**
   * Recovers committed operations written after the specified checkpoint.
   *
   * <p>The checkpoint must represent a complete transaction boundary.
   *
   * @param walPath path to the WAL file
   * @param checkpointLsn last WAL sequence number already represented in durable storage
   * @return immutable list of recovered records in WAL order
   * @throws IOException if reading or deserializing the WAL fails
   */
  public List<WalRecord> recover(Path walPath, LogSequenceNumber checkpointLsn) throws IOException {

    Objects.requireNonNull(walPath, "WAL path must not be null");
    Objects.requireNonNull(checkpointLsn, "Checkpoint LSN must not be null");

    repairTornTail(walPath);

    List<WalRecord> records;

    try (WalReader reader = new WalReader(walPath, serializer)) {
      records = reader.readAll();
    }

    long lastIncludedLsn = checkpointLsn.getValue();

    List<WalRecord> recordsAfterCheckpoint =
        records.stream().filter(record -> record.getLsn().getValue() > lastIncludedLsn).toList();

    Map<TransactionId, List<WalRecord>> transactions = new HashMap<>();
    Set<TransactionId> committedTransactions = new HashSet<>();
    Set<TransactionId> abortedTransactions = new HashSet<>();

    for (WalRecord record : recordsAfterCheckpoint) {
      TransactionId transactionId = record.getTransactionId();

      transactions.computeIfAbsent(transactionId, ignored -> new ArrayList<>()).add(record);

      switch (record.getType()) {
        case COMMIT:
          committedTransactions.add(transactionId);
          break;

        case ABORT:
          abortedTransactions.add(transactionId);
          break;

        case BEGIN:
        case PUT:
        case DELETE:
          break;

        default:
          throw new IllegalStateException("Unexpected WAL record type: " + record.getType());
      }
    }

    List<WalRecord> recoveredRecords = new ArrayList<>();

    for (WalRecord record : recordsAfterCheckpoint) {
      TransactionId transactionId = record.getTransactionId();

      if (committedTransactions.contains(transactionId)
          && !abortedTransactions.contains(transactionId)
          && record.getType() != WalRecordType.COMMIT
          && record.getType() != WalRecordType.ABORT) {
        recoveredRecords.add(record);
      }
    }

    return Collections.unmodifiableList(recoveredRecords);
  }

  /**
   * Removes an incomplete final WAL record, preserving all complete valid records.
   *
   * <p>Complete but corrupted records are not discarded and cause recovery to fail.
   *
   * @param walPath path to the WAL file
   * @throws IOException if the WAL contains a complete invalid record or cannot be repaired
   */
  public void repairTornTail(Path walPath) throws IOException {
    Objects.requireNonNull(walPath, "WAL path must not be null");

    if (!Files.exists(walPath)) {
      return;
    }

    final int maxRecordSize = 128 * 1024 * 1024;

    try (FileChannel channel =
        FileChannel.open(walPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {

      long fileSize = channel.size();
      long validOffset = 0L;

      while (validOffset < fileSize) {
        channel.position(validOffset);

        ByteBuffer lengthBuffer = ByteBuffer.allocate(Integer.BYTES);
        int headerBytesRead = readFullyOrEOF(channel, lengthBuffer);

        // An incomplete length prefix can only be a torn final record.
        if (headerBytesRead < Integer.BYTES) {
          channel.truncate(validOffset);
          channel.force(true);
          return;
        }

        lengthBuffer.flip();
        int recordLength = lengthBuffer.getInt();

        if (recordLength <= 0 || recordLength > maxRecordSize) {
          throw new IOException("Invalid WAL record length: " + recordLength);
        }

        long remainingBytes = fileSize - validOffset - Integer.BYTES;

        // The length is valid, but the final record payload is incomplete.
        if (remainingBytes < recordLength) {
          channel.truncate(validOffset);
          channel.force(true);
          return;
        }

        ByteBuffer recordBuffer = ByteBuffer.allocate(recordLength);
        int recordBytesRead = readFullyOrEOF(channel, recordBuffer);

        if (recordBytesRead != recordLength) {
          throw new IOException("Unable to read complete WAL record");
        }

        // A complete record must pass checksum and format validation.
        serializer.deserialize(recordBuffer.array());

        validOffset += Integer.BYTES + recordLength;
      }
    }
  }

  private int readFullyOrEOF(FileChannel channel, ByteBuffer buffer) throws IOException {
    int totalBytesRead = 0;

    while (buffer.hasRemaining()) {
      int bytesRead = channel.read(buffer);

      if (bytesRead < 0) {
        break;
      }

      if (bytesRead == 0) {
        continue;
      }

      totalBytesRead += bytesRead;
    }

    return totalBytesRead;
  }
}
