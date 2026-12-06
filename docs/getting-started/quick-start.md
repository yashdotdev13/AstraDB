# Quick Start

This guide walks you through setting up AstraDB locally, starting an AstraDB node, executing SQL statements, and verifying persistent storage.

## Prerequisites

Before getting started, make sure you have:

- Java 21
- Git

AstraDB includes a Maven Wrapper, so you do not need to install Maven separately.

For more details, see [Prerequisites](prerequisites.md).

## 1. Clone the Repository

```bash
git clone https://github.com/yashdotdev13/AstraDB.git
cd AstraDB
```

## 2. Build the Project

Build all modules and run the verification tests.

**Windows (PowerShell):**

```powershell
.\mvnw.cmd clean verify
```

**Linux/macOS:**

```bash
./mvnw clean verify
```

## 3. Start an AstraDB Node

From the repository root, start the Spring Boot node.

**Windows (PowerShell):**

```powershell
.\mvnw.cmd -f .\astra-node\pom.xml spring-boot:run "-Dspring-boot.run.arguments=--astra.raft.storage-path=./data/raft-demo --astra.sql.storage.database-path=./data/sql-demo --astra.sql.storage.wal-path=./data/sql-wal-demo/astra.wal"
```

**Linux/macOS:**

```bash
./mvnw -f ./astra-node/pom.xml spring-boot:run "-Dspring-boot.run.arguments=--astra.raft.storage-path=./data/raft-demo --astra.sql.storage.database-path=./data/sql-demo --astra.sql.storage.wal-path=./data/sql-wal-demo/astra.wal"
```

The node starts on port `8081`.

The storage paths above isolate this quick-start environment from other local development data. Reuse the same paths when restarting the node to access the same database.

## 4. Verify Node Health

Check whether the node is running:

```bash
curl http://localhost:8081/actuator/health
```

Expected response:

```json
{
  "status": "UP"
}
```

## 5. Execute SQL Statements

AstraDB exposes a REST endpoint for SQL execution:

```text
POST http://localhost:8081/api/v1/sql/execute
```

The endpoint accepts a JSON request containing the SQL statement.

### Insert a Record

**PowerShell:**

```powershell
$body = @{
    sql = "INSERT INTO users (id, name, age) VALUES (1, 'Yash', 21)"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### Retrieve Records

```powershell
$body = @{
    sql = "SELECT * FROM users"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### Update a Record

```powershell
$body = @{
    sql = "UPDATE users SET age = 25 WHERE id = 1"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

### Delete a Record

```powershell
$body = @{
    sql = "DELETE FROM users WHERE id = 1"
} | ConvertTo-Json

Invoke-RestMethod `
    -Uri "http://localhost:8081/api/v1/sql/execute" `
    -Method Post `
    -ContentType "application/json" `
    -Body $body | ConvertTo-Json -Depth 10
```

## 6. Verify Data Persistence

AstraDB uses a WAL-backed RocksDB MVCC storage implementation.

You can verify persistence across node restarts:

1. Insert records into the `users` table.
2. Execute a SELECT statement and verify the results.
3. Stop the node using `Ctrl + C`.
4. Start the node again using the exact same storage paths.
5. Execute SELECT again.

Previously committed records should remain available after restarting the node.

## Current SQL Support

The integrated node runtime currently dispatches the following statement types:

| Statement | Description |
|---|---|
| SELECT | Retrieve records |
| INSERT | Insert records |
| UPDATE | Modify existing records |
| DELETE | Delete records |

The current runtime provides a predefined `users` table:

| Column | Type | Nullable |
|---|---|---|
| id | INTEGER | No |
| name | VARCHAR | Yes |
| age | INTEGER | Yes |

## Important Notes

- The current SQL REST runtime operates as a single-node execution environment.
- SQL operations are persisted through RocksDB and the write-ahead log.
- SQL execution is not yet integrated with Raft replication.
- Cluster management and sharding are still under development.

For more information about the architecture and implementation, see the [project documentation](../README.md).