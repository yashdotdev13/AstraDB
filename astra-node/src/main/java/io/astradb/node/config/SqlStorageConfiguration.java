package io.astradb.node.config;

import io.astradb.common.time.HybridTimestampOracle;
import io.astradb.queryexecutor.storage.RelationalRowSerializer;
import io.astradb.sql.model.RelationalRow;
import io.astradb.storage.mvcc.SnapshotManager;
import io.astradb.storage.rocksdb.StringKeySerializer;
import io.astradb.storage.rocksdb.WalBackedRocksDbMvccStore;
import io.astradb.transaction.TransactionManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.rocksdb.RocksDBException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configures persistent SQL storage and transaction infrastructure.
 *
 * <p>SQL storage uses independent RocksDB and WAL paths, separate from Raft persistence.
 */
@Configuration
public class SqlStorageConfiguration {

  @Bean(destroyMethod = "close")
  public WalBackedRocksDbMvccStore<String, RelationalRow> sqlMvccStore(
      @Value("${astra.sql.storage.database-path:./data/sql-db}") String databasePath,
      @Value("${astra.sql.storage.wal-path:./data/sql-wal/astra.wal}") String walPath) {

    Path database = Path.of(databasePath).toAbsolutePath().normalize();
    Path wal = Path.of(walPath).toAbsolutePath().normalize();

    createStorageDirectory(database);

    try {
      return WalBackedRocksDbMvccStore.open(
          database, wal, new StringKeySerializer(), new RelationalRowSerializer());
    } catch (RocksDBException | IOException exception) {
      throw new IllegalStateException("Failed to initialize AstraDB SQL storage", exception);
    }
  }

  @Bean
  public HybridTimestampOracle sqlTimestampOracle() {
    return new HybridTimestampOracle();
  }

  @Bean
  public SnapshotManager sqlSnapshotManager() {
    return new SnapshotManager();
  }

  @Bean
  public TransactionManager<String, RelationalRow> sqlTransactionManager(
      WalBackedRocksDbMvccStore<String, RelationalRow> sqlMvccStore,
      HybridTimestampOracle sqlTimestampOracle,
      SnapshotManager sqlSnapshotManager) {

    return new TransactionManager<>(sqlMvccStore, sqlTimestampOracle, sqlSnapshotManager);
  }

  private void createStorageDirectory(Path databasePath) {
    try {
      Files.createDirectories(databasePath);
    } catch (IOException exception) {
      throw new IllegalStateException(
          "Failed to create SQL storage directory: " + databasePath, exception);
    }
  }
}
