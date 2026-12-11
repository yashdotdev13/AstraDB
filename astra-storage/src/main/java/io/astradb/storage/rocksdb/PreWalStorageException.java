package io.astradb.storage.rocksdb;

/**
 * Indicates that a storage operation failed before its transaction was appended to the WAL.
 *
 * <p>Because WAL processing has not started, the transaction is known not to have committed.
 */
public final class PreWalStorageException extends RuntimeException {

  public PreWalStorageException(String message, Throwable cause) {
    super(message, cause);
  }
}
