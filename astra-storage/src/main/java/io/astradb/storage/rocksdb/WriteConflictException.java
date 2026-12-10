package io.astradb.storage.rocksdb;

/**
 * Indicates that a transaction attempted to modify a key that was changed after the transaction's
 * read snapshot was established.
 */
public class WriteConflictException extends RuntimeException {

  public WriteConflictException(String message) {
    super(message);
  }
}
