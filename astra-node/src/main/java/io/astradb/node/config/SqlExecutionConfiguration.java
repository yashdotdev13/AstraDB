package io.astradb.node.config;

import io.astradb.queryexecutor.execution.SqlExecutionCoordinator;
import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.SqlColumn;
import io.astradb.sql.model.SqlSchema;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.planning.SqlPlanner;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Configures the SQL planning and execution pipeline. */
@Configuration
public class SqlExecutionConfiguration {

  @Bean
  public SqlPlanner sqlPlanner() {
    return new SqlPlanner();
  }

  @Bean
  public TransactionBackedRelationalTableAccess relationalTableAccess() {
    return new TransactionBackedRelationalTableAccess();
  }

  @Bean
  public SqlSchema sqlSchema() {
    SqlTable users =
        new SqlTable(
            "users",
            List.of(
                new SqlColumn("id", "INTEGER", false),
                new SqlColumn("name", "VARCHAR", true),
                new SqlColumn("age", "INTEGER", true)));

    return new SqlSchema(List.of(users));
  }

  @Bean
  public SqlExecutionCoordinator sqlExecutionCoordinator(
      SqlPlanner sqlPlanner, TransactionBackedRelationalTableAccess tableAccess) {

    return new SqlExecutionCoordinator(sqlPlanner, tableAccess);
  }
}
