# SQL API

This document describes the SQL HTTP API exposed by the AstraDB node.

> **Implementation status:** The integrated SQL runtime currently
> operates as a single-node execution path. SQL operations use
> RocksDB/WAL-backed storage, but are not yet replicated through Raft.

## 1. Endpoint

Property                Value
  ----------------------- -------------------------
Method                  `POST`
Path                    `/api/v1/sql/execute`
Content type            `application/json`
Default local address   `http://localhost:8081`

``` text
POST http://localhost:8081/api/v1/sql/execute
```

## 2. Request

Send a JSON object containing the SQL statement in the `sql` property:

``` json
{
  "sql": "SELECT * FROM users"
}
```

The SQL value must not be blank.

## 3. Response

The response contains:

  -----------------------------------------------------------------------
Field                               Description
  ----------------------------------- -----------------------------------
`statementType`                     Classified statement type, such as
`SELECT` or `INSERT`

`rows`                              Result rows. Each row contains a
`values` array

`affectedRows`                      Number of rows affected by DML;
SELECT returns `0`
  -----------------------------------------------------------------------

Example SELECT response:

``` json
{
  "statementType": "SELECT",
  "rows": [
    {
      "values": [1, "Yash", 21]
    }
  ],
  "affectedRows": 0
}
```

Example INSERT response:

``` json
{
  "statementType": "INSERT",
  "rows": [],
  "affectedRows": 1
}
```

The order of values follows the selected column order. For `SELECT *`,
it follows the table schema order.

## 4. Current table schema

The integrated node runtime currently exposes a predefined `users`
table:

Column   SQL type    Nullable
  -------- ----------- ----------
`id`     `INTEGER`   No
`name`   `VARCHAR`   Yes
`age`    `INTEGER`   Yes

## 5. Examples

Start the node before sending requests. The following examples use
Windows PowerShell.

### Check node health

``` powershell
Invoke-RestMethod -Uri "http://localhost:8081/actuator/health"
```

### INSERT

``` powershell
$body = @{
    sql = "INSERT INTO users (id, name, age) VALUES (1, 'Yash', 21)"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### Multi-row INSERT

``` powershell
$body = @{
    sql = "INSERT INTO users (id, name, age) VALUES (2, 'Rahul', 23), (3, 'Asha', 24)"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### SELECT

``` powershell
$body = @{
    sql = "SELECT * FROM users"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### SELECT with a filter

``` powershell
$body = @{
    sql = "SELECT * FROM users WHERE id = 1"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### UPDATE

``` powershell
$body = @{
    sql = "UPDATE users SET age = 25 WHERE id = 1"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### DELETE

``` powershell
$body = @{
    sql = "DELETE FROM users WHERE id = 1"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

## 6. Supported statement types in the node runtime

The integrated node runtime currently dispatches:

Statement   Node runtime
  ----------- --------------
`SELECT`    Dispatched
`INSERT`    Dispatched
`UPDATE`    Dispatched
`DELETE`    Dispatched

This describes the node's current dispatch path, not every SQL construct
supported by Calcite or the lower-level SQL executor. Successful parsing
or validation does not guarantee that every SQL form can be executed.
Physical SELECT translation and DML execution support defined subsets of
plans and statement forms. See [SQL Processing](sql-processing.md) for
details.

## 7. Errors and validation

The controller rejects a request whose SQL value is blank. Further
failures can occur during parsing, schema validation, planning, physical
translation, execution, or transaction handling.

The SQL processing layer distinguishes errors including:

-   `SqlParseException` --- SQL syntax parsing failure.
-   `SqlValidationException` --- schema or semantic validation failure.
-   `SqlPlanningException` --- logical planning failure.
-   `QueryExecutionException` or an unsupported-operation error ---
    execution or unsupported-plan failure.

The exact HTTP status and error response body depend on the node's
exception handling configuration. Clients should not assume a particular
error JSON shape unless it is defined by the API implementation.

## 8. Persistence and transaction behavior

The node's SQL service manages a transaction for each HTTP SQL execution
request. Successful statements are committed by the service; failures
are rolled back when the transaction remains in the active state.

SQL storage uses RocksDB with a write-ahead log and MVCC-oriented
version management. Data remains available after a node restart when the
same database and WAL paths are reused.

To verify persistence:

1.  Start the node with explicit SQL database and WAL paths.
2.  Insert records and query them.
3.  Stop the node.
4.  Restart it with the same storage paths.
5.  Run SELECT again and verify the records.

The SQL persistence path is currently single-node and is not integrated
with Raft replication.

## 9. Runnable SQL examples

Runnable CRUD examples are available in [basic-crud.sql](https://github.com/yashdotdev13/AstraDB/blob/main/examples/sql/basic-crud.sql).

The file demonstrates multi-row INSERT, SELECT, filtering, UPDATE, and DELETE.

Execute each SQL statement separately using the POST /api/v1/sql/execute endpoint.
The endpoint accepts one SQL statement per request; do not submit the entire file as one request.

## 10. Related documentation

-   [Quick Start](../getting-started/quick-start.md) --- build and start
    AstraDB, execute SQL, and verify persistence.
-   [SQL Processing](sql-processing.md) --- parsing, validation,
    planning, dispatch, and implementation boundaries.
-   [Logical Planning](logical-planning.md) --- Calcite relational plans
    and logical optimization.
-   [Physical Execution](physical-execution.md) --- physical operator
    translation and execution.
-   [Storage Engine](../storage/storage-engine.md) --- persistent
    storage implementation.
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
    --- transaction states and lifecycle behavior.
-   [MVCC](../transactions/mvcc.md) --- version visibility and snapshot
    behavior.
