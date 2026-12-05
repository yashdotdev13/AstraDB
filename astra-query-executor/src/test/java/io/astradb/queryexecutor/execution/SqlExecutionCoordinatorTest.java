package io.astradb.queryexecutor.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.astradb.common.time.HybridTimestampOracle;
import io.astradb.queryexecutor.exception.QueryExecutionException;
import io.astradb.queryexecutor.model.SqlExecutionResult;
import io.astradb.queryexecutor.statistics.StatisticsCatalog;
import io.astradb.queryexecutor.statistics.StatisticsCollector;
import io.astradb.queryexecutor.statistics.StatisticsService;
import io.astradb.queryexecutor.storage.RelationalRowSerializer;
import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.*;
import io.astradb.sql.planning.SqlPlanner;
import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.StatisticsProvider;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.storage.mvcc.SnapshotManager;
import io.astradb.storage.rocksdb.StringKeySerializer;
import io.astradb.storage.rocksdb.WalBackedRocksDbMvccStore;
import io.astradb.transaction.Transaction;
import io.astradb.transaction.TransactionManager;
import io.astradb.transaction.TransactionState;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlExecutionCoordinatorTest {

  @TempDir Path tempDir;

  private WalBackedRocksDbMvccStore<String, RelationalRow> store;

  private TransactionManager<String, RelationalRow> transactionManager;

  private TransactionBackedRelationalTableAccess tableAccess;

  private Transaction<String, RelationalRow> activeTransaction;

  private SqlExecutionCoordinator coordinator;

  private final SqlPlanner sqlPlanner = new SqlPlanner();

  private final SqlTable usersTable =
      new SqlTable(
          "users",
          List.of(new SqlColumn("id", "INTEGER", false), new SqlColumn("name", "VARCHAR", false)));

  private final SqlTable ordersTable =
      new SqlTable(
          "orders",
          List.of(
              new SqlColumn("order_id", "INTEGER", false),
              new SqlColumn("user_id", "INTEGER", false),
              new SqlColumn("amount", "DECIMAL", false)));

  // Dedicated tables for composite Hash Join integration tests.
  private final SqlTable compositeUsersTable =
      new SqlTable(
          "composite_users",
          List.of(
              new SqlColumn("tenant_id", "INTEGER", false),
              new SqlColumn("user_id", "INTEGER", false),
              new SqlColumn("name", "VARCHAR", false)));

  private final SqlTable compositeOrdersTable =
      new SqlTable(
          "composite_orders",
          List.of(
              new SqlColumn("tenant_id", "INTEGER", false),
              new SqlColumn("user_id", "INTEGER", false),
              new SqlColumn("order_id", "INTEGER", false),
              new SqlColumn("amount", "DECIMAL", false)));

  private final SqlSchema schema =
      new SqlSchema(List.of(usersTable, ordersTable, compositeUsersTable, compositeOrdersTable));

  @BeforeEach
  void setUp() throws Exception {
    store =
        WalBackedRocksDbMvccStore.open(
            tempDir.resolve("rocksdb"),
            tempDir.resolve("store.wal"),
            new StringKeySerializer(),
            new RelationalRowSerializer());

    transactionManager =
        new TransactionManager<>(store, new HybridTimestampOracle(), new SnapshotManager());

    tableAccess = new TransactionBackedRelationalTableAccess();

    coordinator = new SqlExecutionCoordinator(sqlPlanner, tableAccess);

    activeTransaction = transactionManager.begin();
  }

  @AfterEach
  void tearDown() throws Exception {
    if (activeTransaction != null && activeTransaction.getState() == TransactionState.ACTIVE) {
      transactionManager.rollback(activeTransaction.getId());
    }

    if (store != null) {
      store.close();
    }
  }

  @Test
  void shouldInsertAndSelectWithinSameTransaction() {
    SqlExecutionResult insertResult =
        coordinator.execute(
            "INSERT INTO users (id, name) VALUES (1, 'Yash')", schema, activeTransaction);

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT id, name FROM users WHERE id = 1", schema, activeTransaction);

    assertEquals(1, insertResult.affectedRows());
    assertEquals(0, insertResult.rows().size());

    assertEquals(1, selectResult.rows().size());
    assertEquals(1, selectResult.rows().get(0).getValue(0));
    assertEquals("Yash", selectResult.rows().get(0).getValue(1));
  }

  @Test
  void shouldExecuteMultipleInsertsAndSelectAllRows() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Yash'), (2, 'Alex'), (3, 'John')",
        schema,
        activeTransaction);

    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (4, 'Sam')", schema, activeTransaction);

    SqlExecutionResult result =
        coordinator.execute("SELECT name FROM users", schema, activeTransaction);

    assertEquals(4, result.rows().size());

    Set<Object> names =
        result.rows().stream().map(row -> row.getValue(0)).collect(Collectors.toSet());

    assertEquals(Set.of("Yash", "Alex", "John", "Sam"), names);
  }

  @Test
  void shouldPersistInsertedRowsAfterCommit() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Yash')", schema, activeTransaction);

    transactionManager.commit(activeTransaction.getId());
    activeTransaction = null;

    Transaction<String, RelationalRow> readTransaction = transactionManager.begin();

    try {
      SqlExecutionResult result =
          coordinator.execute("SELECT id, name FROM users", schema, readTransaction);

      assertEquals(1, result.rows().size());
      assertEquals(1, result.rows().get(0).getValue(0));
      assertEquals("Yash", result.rows().get(0).getValue(1));
    } finally {
      transactionManager.rollback(readTransaction.getId());
    }
  }

  @Test
  void shouldNotExposeInsertedRowsAfterRollback() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Yash')", schema, activeTransaction);

    transactionManager.rollback(activeTransaction.getId());
    activeTransaction = null;

    Transaction<String, RelationalRow> readTransaction = transactionManager.begin();

    try {
      SqlExecutionResult result =
          coordinator.execute("SELECT id, name FROM users", schema, readTransaction);

      assertEquals(0, result.rows().size());
    } finally {
      transactionManager.rollback(readTransaction.getId());
    }
  }

  @Test
  void shouldRejectUnsupportedSqlStatement() {
    assertThrows(
        QueryExecutionException.class,
        () -> coordinator.execute("VALUES (1)", schema, activeTransaction));
  }

  @Test
  void shouldUpdateAndSelectWithinSameTransaction() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Yash'), (2, 'Alex')", schema, activeTransaction);

    SqlExecutionResult updateResult =
        coordinator.execute(
            "UPDATE users SET name = 'Updated' WHERE id = 1", schema, activeTransaction);

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT id, name FROM users WHERE id = 1", schema, activeTransaction);

    assertEquals(1, updateResult.affectedRows());
    assertEquals(1, selectResult.rows().size());
    assertEquals(1, selectResult.rows().get(0).getValue(0));
    assertEquals("Updated", selectResult.rows().get(0).getValue(1));
  }

  @Test
  void shouldReturnZeroWhenUpdateMatchesNoRows() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Yash')", schema, activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            "UPDATE users SET name = 'Updated' WHERE id = 999", schema, activeTransaction);

    assertEquals(0, result.affectedRows());
  }

  @Test
  void shouldDeleteMatchingRow() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    SqlExecutionResult result =
        coordinator.execute("DELETE FROM users WHERE id = 1", schema, activeTransaction);

    assertEquals(SqlStatementType.DELETE, result.statementType());
    assertEquals(1, result.affectedRows());

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT * FROM users", schema, activeTransaction);

    assertEquals(1, selectResult.rows().size());
  }

  @Test
  void shouldDeleteMultipleMatchingRows() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Alice'), (2, 'Bob'), (3, 'Charlie')",
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute("DELETE FROM users WHERE id > 1", schema, activeTransaction);

    assertEquals(2, result.affectedRows());

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT * FROM users", schema, activeTransaction);

    assertEquals(1, selectResult.rows().size());
  }

  @Test
  void shouldDeleteAllRowsWhenWhereClauseIsMissing() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    SqlExecutionResult result = coordinator.execute("DELETE FROM users", schema, activeTransaction);

    assertEquals(2, result.affectedRows());

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT * FROM users", schema, activeTransaction);

    assertEquals(0, selectResult.rows().size());
  }

  @Test
  void shouldReturnZeroWhenNoRowsMatchDeleteCondition() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    SqlExecutionResult result =
        coordinator.execute("DELETE FROM users WHERE id = 999", schema, activeTransaction);

    assertEquals(0, result.affectedRows());

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT * FROM users", schema, activeTransaction);

    assertEquals(2, selectResult.rows().size());
  }

  @Test
  void shouldRollbackDeleteAndRestoreOriginalRows() {
    // Step 1: Insert seed data.
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    // Step 2: Commit seed data.
    transactionManager.commit(activeTransaction.getId());

    // Step 3: Start a new transaction for DELETE.
    activeTransaction = transactionManager.begin();

    SqlExecutionResult deleteResult =
        coordinator.execute("DELETE FROM users WHERE id = 1", schema, activeTransaction);

    assertEquals(1, deleteResult.affectedRows());

    // Step 4: Roll back DELETE.
    transactionManager.rollback(activeTransaction.getId());

    // Step 5: Start another transaction and verify.
    activeTransaction = transactionManager.begin();

    SqlExecutionResult selectResult =
        coordinator.execute("SELECT * FROM users", schema, activeTransaction);

    assertEquals(2, selectResult.rows().size());
  }

  @Test
  void shouldExecuteInnerJoinAndReturnMatchingRows() {
    // Insert users.
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Alice'), (2, 'Bob'), (3, 'Charlie')",
        schema,
        activeTransaction);

    // Insert orders. Alice has two orders; Bob has one.
    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES "
            + "(101, 1, 500), (102, 1, 700), (103, 2, 300)",
        schema,
        activeTransaction);

    // Execute INNER JOIN.
    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.id, u.name, o.order_id, o.amount
                    FROM users u
                    INNER JOIN orders o ON u.id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(SqlStatementType.SELECT, result.statementType());
    assertEquals(3, result.rows().size());

    Set<String> actualRows =
        result.rows().stream()
            .map(
                row ->
                    row.getValue(0)
                        + "|"
                        + row.getValue(1)
                        + "|"
                        + row.getValue(2)
                        + "|"
                        + row.getValue(3))
            .collect(Collectors.toSet());

    assertEquals(Set.of("1|Alice|101|500", "1|Alice|102|700", "2|Bob|103|300"), actualRows);
  }

  @Test
  void shouldReturnEmptyResultWhenInnerJoinHasNoMatches() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice')", schema, activeTransaction);

    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES (101, 999, 500)",
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.id, u.name, o.order_id
                    FROM users u
                    INNER JOIN orders o ON u.id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(0, result.rows().size());
  }

  @Test
  void shouldExecuteLeftJoinAndPreserveUnmatchedRows() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Alice'), (2, 'Bob'), (3, 'Charlie')",
        schema,
        activeTransaction);

    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES "
            + "(101, 1, 500), (102, 1, 700), (103, 2, 300)",
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.id, u.name, o.order_id, o.amount
                    FROM users u
                    LEFT JOIN orders o ON u.id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(SqlStatementType.SELECT, result.statementType());
    assertEquals(4, result.rows().size());

    var charlieRow =
        result.rows().stream().filter(row -> row.getValue(0).equals(3)).findFirst().orElseThrow();

    assertEquals("Charlie", charlieRow.getValue(1));
    assertEquals(null, charlieRow.getValue(2));
    assertEquals(null, charlieRow.getValue(3));

    long aliceOrders = result.rows().stream().filter(row -> row.getValue(0).equals(1)).count();

    assertEquals(2, aliceOrders);
  }

  @Test
  void shouldExecuteLeftJoinWhenRightTableIsEmpty() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.id, u.name, o.order_id, o.amount
                    FROM users u
                    LEFT JOIN orders o ON u.id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(2, result.rows().size());

    for (var row : result.rows()) {
      assertEquals(null, row.getValue(2));
      assertEquals(null, row.getValue(3));
    }
  }

  @Test
  void shouldExecuteHashJoinWhenRightKeyAppearsFirstInCondition() {
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Alice'), (2, 'Bob'), (3, 'Charlie')",
        schema,
        activeTransaction);

    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES "
            + "(101, 1, 500), (102, 1, 700), (103, 2, 300)",
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.id, u.name, o.order_id
                    FROM users u
                    INNER JOIN orders o ON o.user_id = u.id
                    """,
            schema,
            activeTransaction);

    assertEquals(SqlStatementType.SELECT, result.statementType());
    assertEquals(3, result.rows().size());

    long aliceOrders = result.rows().stream().filter(row -> row.getValue(0).equals(1)).count();

    assertEquals(2, aliceOrders);

    long bobOrders = result.rows().stream().filter(row -> row.getValue(0).equals(2)).count();

    assertEquals(1, bobOrders);
  }

  // ---------------------------------------------------------------------------
  // Composite Hash Join integration tests
  // ---------------------------------------------------------------------------

  @Test
  void shouldExecuteCompositeHashJoinAndReturnMatchingRows() {
    coordinator.execute(
        """
            INSERT INTO composite_users (tenant_id, user_id, name) VALUES
            (1, 10, 'Alice'),
            (1, 20, 'Bob'),
            (2, 10, 'Charlie')
            """,
        schema,
        activeTransaction);

    coordinator.execute(
        """
            INSERT INTO composite_orders (tenant_id, user_id, order_id, amount) VALUES
            (1, 10, 101, 500),
            (1, 10, 102, 700),
            (1, 20, 103, 300),
            (2, 10, 104, 900),
            (3, 10, 105, 100)
            """,
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.tenant_id, u.user_id, u.name, o.order_id, o.amount
                    FROM composite_users u
                    INNER JOIN composite_orders o
                        ON u.tenant_id = o.tenant_id
                        AND u.user_id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(SqlStatementType.SELECT, result.statementType());
    assertEquals(4, result.rows().size());

    Set<String> actualRows =
        result.rows().stream()
            .map(
                row ->
                    row.getValue(0)
                        + "|"
                        + row.getValue(1)
                        + "|"
                        + row.getValue(2)
                        + "|"
                        + row.getValue(3)
                        + "|"
                        + row.getValue(4))
            .collect(Collectors.toSet());

    assertEquals(
        Set.of(
            "1|10|Alice|101|500", "1|10|Alice|102|700", "1|20|Bob|103|300", "2|10|Charlie|104|900"),
        actualRows);
  }

  @Test
  void shouldNotMatchCompositeJoinWhenOnlyOneKeyComponentMatches() {
    coordinator.execute(
        """
            INSERT INTO composite_users (tenant_id, user_id, name)
            VALUES (1, 10, 'Alice')
            """,
        schema,
        activeTransaction);

    // First row matches tenant_id only.
    // Second row matches user_id only.
    coordinator.execute(
        """
            INSERT INTO composite_orders (tenant_id, user_id, order_id, amount) VALUES
            (1, 99, 101, 500),
            (2, 10, 102, 700)
            """,
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.tenant_id, u.user_id, o.order_id
                    FROM composite_users u
                    INNER JOIN composite_orders o
                        ON u.tenant_id = o.tenant_id
                        AND u.user_id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(0, result.rows().size());
  }

  @Test
  void shouldReturnMultipleRowsForDuplicateCompositeJoinKeys() {
    coordinator.execute(
        """
            INSERT INTO composite_users (tenant_id, user_id, name)
            VALUES (1, 10, 'Alice')
            """,
        schema,
        activeTransaction);

    coordinator.execute(
        """
            INSERT INTO composite_orders (tenant_id, user_id, order_id, amount) VALUES
            (1, 10, 101, 500),
            (1, 10, 102, 700),
            (1, 10, 103, 900)
            """,
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.name, o.order_id
                    FROM composite_users u
                    INNER JOIN composite_orders o
                        ON u.tenant_id = o.tenant_id
                        AND u.user_id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(3, result.rows().size());

    Set<String> actualRows =
        result.rows().stream()
            .map(row -> row.getValue(0) + "|" + row.getValue(1))
            .collect(Collectors.toSet());

    assertEquals(Set.of("Alice|101", "Alice|102", "Alice|103"), actualRows);
  }

  @Test
  void shouldExecuteCompositeHashJoinWhenRightKeysAppearFirstInCondition() {
    coordinator.execute(
        """
            INSERT INTO composite_users (tenant_id, user_id, name) VALUES
            (1, 10, 'Alice'),
            (1, 20, 'Bob'),
            (2, 10, 'Charlie')
            """,
        schema,
        activeTransaction);

    coordinator.execute(
        """
            INSERT INTO composite_orders (tenant_id, user_id, order_id, amount) VALUES
            (1, 10, 101, 500),
            (1, 20, 102, 700),
            (2, 10, 103, 900)
            """,
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.name, o.order_id
                    FROM composite_users u
                    INNER JOIN composite_orders o
                        ON o.tenant_id = u.tenant_id
                        AND o.user_id = u.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(3, result.rows().size());

    Set<String> actualRows =
        result.rows().stream()
            .map(row -> row.getValue(0) + "|" + row.getValue(1))
            .collect(Collectors.toSet());

    assertEquals(Set.of("Alice|101", "Bob|102", "Charlie|103"), actualRows);
  }

  @Test
  void shouldReturnEmptyResultWhenRightTableIsEmptyForCompositeHashJoin() {
    coordinator.execute(
        """
            INSERT INTO composite_users (tenant_id, user_id, name) VALUES
            (1, 10, 'Alice'),
            (1, 20, 'Bob')
            """,
        schema,
        activeTransaction);

    SqlExecutionResult result =
        coordinator.execute(
            """
                    SELECT u.name, o.order_id
                    FROM composite_users u
                    INNER JOIN composite_orders o
                        ON u.tenant_id = o.tenant_id
                        AND u.user_id = o.user_id
                    """,
            schema,
            activeTransaction);

    assertEquals(0, result.rows().size());
  }

  @Test
  void shouldUseInjectedStatisticsProviderDuringJoinExecution() {

    Set<String> queriedTables = new HashSet<>();

    StatisticsProvider statisticsProvider =
        tableName -> {
          queriedTables.add(tableName.toUpperCase(Locale.ROOT));

          return switch (tableName.toUpperCase(Locale.ROOT)) {
            case "USERS" ->
                Optional.of(new TableStatistics(1_000, Map.of("ID", new ColumnStatistics(100, 0))));

            case "ORDERS" ->
                Optional.of(
                    new TableStatistics(5_000, Map.of("USER_ID", new ColumnStatistics(100, 0))));

            default -> Optional.empty();
          };
        };

    SqlExecutionCoordinator statisticsAwareCoordinator =
        new SqlExecutionCoordinator(sqlPlanner, tableAccess, statisticsProvider);

    // Insert data using the existing coordinator.
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES (1, 'Alice'), (2, 'Bob')", schema, activeTransaction);

    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES (101, 1, 500)",
        schema,
        activeTransaction);

    // Execute JOIN using the statistics-aware coordinator.
    SqlExecutionResult result =
        statisticsAwareCoordinator.execute(
            """
                        SELECT u.id, u.name, o.order_id
                        FROM users u
                        INNER JOIN orders o ON u.id = o.user_id
                        """,
            schema,
            activeTransaction);

    assertEquals(1, result.rows().size());
    assertEquals(1, result.rows().get(0).getValue(0));
    assertEquals("Alice", result.rows().get(0).getValue(1));
    assertEquals(101, result.rows().get(0).getValue(2));

    // Verify that the coordinator's physical planner requested both table statistics.
    assertEquals(Set.of("USERS", "ORDERS"), queriedTables);
  }

  @Test
  void shouldExecuteJoinUsingStatisticsCollectedFromCommittedData() {

    // 1. Insert users and orders using the active transaction.
    coordinator.execute(
        "INSERT INTO users (id, name) VALUES " + "(1, 'Alice'), (2, 'Bob')",
        schema,
        activeTransaction);

    coordinator.execute(
        "INSERT INTO orders (order_id, user_id, amount) VALUES "
            + "(101, 1, 500), (102, 1, 700), (103, 2, 300)",
        schema,
        activeTransaction);

    // 2. Commit the inserted data.
    transactionManager.commit(activeTransaction.getId());
    activeTransaction = null;

    // 3. Start a fresh transaction to read committed data.
    activeTransaction = transactionManager.begin();

    // 4. Create the statistics infrastructure.
    StatisticsCatalog catalog = new StatisticsCatalog();

    StatisticsCollector collector = new StatisticsCollector(tableAccess);

    StatisticsService statisticsService = new StatisticsService(collector, catalog);

    // 5. Analyze both tables using the committed snapshot.
    TableStatistics usersStatistics = statisticsService.analyzeTable(usersTable, activeTransaction);

    TableStatistics ordersStatistics =
        statisticsService.analyzeTable(ordersTable, activeTransaction);

    // 6. Verify collected statistics.
    assertEquals(2, usersStatistics.rowCount());
    assertEquals(3, ordersStatistics.rowCount());

    assertEquals(2, usersStatistics.findColumnStatistics("id").orElseThrow().distinctCount());

    assertEquals(2, ordersStatistics.findColumnStatistics("user_id").orElseThrow().distinctCount());

    // 7. Inject the same catalog into the SQL execution coordinator.
    SqlExecutionCoordinator statisticsAwareCoordinator =
        new SqlExecutionCoordinator(sqlPlanner, tableAccess, catalog);

    // 8. Execute JOIN using the collected statistics.
    SqlExecutionResult result =
        statisticsAwareCoordinator.execute(
            """
                        SELECT u.id, u.name, o.order_id
                        FROM users u
                        INNER JOIN orders o ON u.id = o.user_id
                        """,
            schema,
            activeTransaction);

    // 9. Verify actual query results.
    assertEquals(3, result.rows().size());

    Set<String> actualRows =
        result.rows().stream()
            .map(row -> row.getValue(0) + "|" + row.getValue(1) + "|" + row.getValue(2))
            .collect(Collectors.toSet());

    assertEquals(Set.of("1|Alice|101", "1|Alice|102", "2|Bob|103"), actualRows);
  }
}
