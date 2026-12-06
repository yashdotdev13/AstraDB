package io.astradb.node.service;

import io.astradb.queryexecutor.execution.SqlExecutionCoordinator;
import io.astradb.queryexecutor.model.SqlExecutionResult;
import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlSchema;
import io.astradb.storage.mvcc.TransactionId;
import io.astradb.transaction.Transaction;
import io.astradb.transaction.TransactionManager;
import io.astradb.transaction.TransactionState;
import org.springframework.stereotype.Service;

/** Executes SQL statements within managed transactions. */
@Service
public class SqlExecutionService {

  private final SqlExecutionCoordinator coordinator;
  private final SqlSchema schema;
  private final TransactionManager<String, RelationalRow> transactionManager;

  public SqlExecutionService(
      SqlExecutionCoordinator coordinator,
      SqlSchema schema,
      TransactionManager<String, RelationalRow> transactionManager) {
    this.coordinator = coordinator;
    this.schema = schema;
    this.transactionManager = transactionManager;
  }

  public SqlExecutionResult execute(String sql) {
    Transaction<String, RelationalRow> transaction = transactionManager.begin();

    try {
      SqlExecutionResult result = coordinator.execute(sql, schema, transaction);
      transactionManager.commit(transaction.getId());
      return result;
    } catch (RuntimeException exception) {
      rollbackIfActive(transaction.getId(), transaction, exception);
      throw exception;
    }
  }

  private void rollbackIfActive(
      TransactionId transactionId,
      Transaction<String, RelationalRow> transaction,
      RuntimeException originalException) {

    if (transaction.getState() == TransactionState.ACTIVE) {
      try {
        transactionManager.rollback(transactionId);
      } catch (RuntimeException rollbackException) {
        originalException.addSuppressed(rollbackException);
      }
    }
  }
}
