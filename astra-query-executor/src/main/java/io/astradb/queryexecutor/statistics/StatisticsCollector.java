package io.astradb.queryexecutor.statistics;

import io.astradb.queryexecutor.storage.TransactionBackedRelationalTableAccess;
import io.astradb.sql.model.RelationalRow;
import io.astradb.sql.model.SqlColumn;
import io.astradb.sql.model.SqlTable;
import io.astradb.sql.statistics.ColumnStatistics;
import io.astradb.sql.statistics.TableStatistics;
import io.astradb.transaction.Transaction;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Collects table and column statistics from transaction-visible rows.
 *
 * <p>Collection performs a full table scan and should be invoked explicitly rather than during
 * every query optimization.
 */
public final class StatisticsCollector {

  private final TransactionBackedRelationalTableAccess tableAccess;

  public StatisticsCollector(TransactionBackedRelationalTableAccess tableAccess) {
    this.tableAccess = Objects.requireNonNull(tableAccess, "Table access must not be null");
  }

  /**
   * Collects statistics for the specified table using the transaction's visible data.
   *
   * @param table table metadata
   * @param transaction active transaction
   * @return collected table statistics
   */
  public TableStatistics collect(SqlTable table, Transaction<String, RelationalRow> transaction) {

    Objects.requireNonNull(table, "Table must not be null");
    Objects.requireNonNull(transaction, "Transaction must not be null");

    Map<String, ColumnAccumulator> accumulators = new HashMap<>();

    for (SqlColumn column : table.columns()) {
      accumulators.put(column.name(), new ColumnAccumulator(isNumeric(column.type())));
    }

    long rowCount = 0;

    for (RelationalRow row : tableAccess.scan(transaction, table)) {
      rowCount++;

      for (int columnIndex = 0; columnIndex < table.columns().size(); columnIndex++) {
        SqlColumn column = table.columns().get(columnIndex);
        accumulators.get(column.name()).accept(row.getValue(columnIndex));
      }
    }

    Map<String, ColumnStatistics> columnStatistics = new HashMap<>();

    accumulators.forEach(
        (columnName, accumulator) -> columnStatistics.put(columnName, accumulator.toStatistics()));

    return new TableStatistics(rowCount, columnStatistics);
  }

  private boolean isNumeric(String type) {
    String normalized = type.trim().toUpperCase();
    int precisionIndex = normalized.indexOf('(');

    if (precisionIndex >= 0) {
      normalized = normalized.substring(0, precisionIndex).trim();
    }

    return switch (normalized) {
      case "TINYINT",
          "SMALLINT",
          "INTEGER",
          "INT",
          "BIGINT",
          "DECIMAL",
          "NUMERIC",
          "FLOAT",
          "REAL",
          "DOUBLE" ->
          true;
      default -> false;
    };
  }

  private static final class ColumnAccumulator {

    private final Set<Object> distinctValues = new HashSet<>();
    private final boolean numeric;
    private long nullCount;
    private BigDecimal minValue;
    private BigDecimal maxValue;

    private ColumnAccumulator(boolean numeric) {
      this.numeric = numeric;
    }

    private void accept(Object value) {
      if (value == null) {
        nullCount++;
        return;
      }

      Object distinctKey = value;

      if (numeric && value instanceof Number number) {
        BigDecimal decimalValue = toBigDecimal(number);

        if (decimalValue != null) {
          distinctKey = decimalValue.stripTrailingZeros();

          if (minValue == null || decimalValue.compareTo(minValue) < 0) {
            minValue = decimalValue;
          }

          if (maxValue == null || decimalValue.compareTo(maxValue) > 0) {
            maxValue = decimalValue;
          }
        }
      }

      distinctValues.add(distinctKey);
    }

    private ColumnStatistics toStatistics() {
      return new ColumnStatistics(
          distinctValues.size(),
          nullCount,
          Optional.ofNullable(minValue),
          Optional.ofNullable(maxValue));
    }

    private BigDecimal toBigDecimal(Number number) {
      if (number instanceof Double doubleValue && !Double.isFinite(doubleValue)) {
        return null;
      }

      if (number instanceof Float floatValue && !Float.isFinite(floatValue)) {
        return null;
      }

      return new BigDecimal(number.toString());
    }
  }
}
