package io.astradb.storage.wal;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Minimal I/O contract used by {@link WalWriter}.
 *
 * <p>Package-private so tests can inject deterministic write and force failures.
 */
interface WalChannel extends AutoCloseable {

  int write(ByteBuffer buffer) throws IOException;

  void force(boolean metadata) throws IOException;

  @Override
  void close() throws IOException;
}
