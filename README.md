&#x20;\<div align="center">   \<img src="docs/assets/astradb-banner.png" alt="AstraDB Logo" width="850"/>

&#x20; \<p>     \<a href="[https://openjdk.org/](https://openjdk.org/)">\<img src="[https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white](https://img.shields.io/badge/Java-21-orange?logo=openjdk\&logoColor=white)" alt="Java 21"/>\</a>     \<a href="[https://maven.apache.org/](https://maven.apache.org/)">\<img src="[https://img.shields.io/badge/Build-Maven-C71A36?logo=apachemaven&logoColor=white](https://img.shields.io/badge/Build-Maven-C71A36?logo=apachemaven\&logoColor=white)" alt="Maven"/>\</a>     \<a href="[https://calcite.apache.org/](https://calcite.apache.org/)">\<img src="[https://img.shields.io/badge/SQL_Planning-Apache_Calcite-2E6E9E](https://img.shields.io/badge/SQL_Planning-Apache_Calcite-2E6E9E)" alt="Apache Calcite"/>\</a>     \<a href="[https://rocksdb.org/](https://rocksdb.org/)">\<img src="[https://img.shields.io/badge/Storage-RocksDB-4B6F9C](https://img.shields.io/badge/Storage-RocksDB-4B6F9C)" alt="RocksDB"/>\</a>     \<a href="[https://github.com/yashdotdev13/AstraDB/releases](https://github.com/yashdotdev13/AstraDB/releases)">\<img src="[https://img.shields.io/badge/Release-v0.1.0--alpha.1-blue](https://img.shields.io/badge/Release-v0.1.0--alpha.1-blue)" alt="Latest Release"/>\</a>     \<img src="[https://img.shields.io/badge/Project-In_Development-yellow](https://img.shields.io/badge/Project-In_Development-yellow)" alt="Project Status"/>   \</p>

&#x20; \<p>     \<strong>A Java-based SQL database engine featuring persistent MVCC storage, SQL query planning and execution, query optimization, and Raft consensus development.\</strong>   \</p> \</div>

---

## Overview

AstraDB is an evolving database project built in Java. It brings together database components for SQL processing, query execution, transactional storage, and distributed coordination.

The project explores how a relational database engine works internally, from SQL parsing and logical planning to physical execution, persistent storage, transaction management, and distributed consensus.

AstraDB is under active development, and individual components have different levels of implementation and integration.

## Core Components

- **SQL Engine** — SQL parsing, validation, relational planning, and logical optimization using Apache Calcite.
- **Query Executor** — Physical relational operators, including scan, filter, projection, aggregation, sorting, and join execution.
- **Storage Engine** — Persistent storage backed by RocksDB, with write-ahead logging and MVCC-oriented version management.
- **Transaction Manager** — Transaction lifecycle, snapshot visibility, commit, and rollback coordination.
- **Query Optimization** — Table and column statistics, cardinality estimation, a CPU/memory cost model, and join strategy selection.
- **Raft Consensus** — Consensus primitives for leader election, log replication, commit tracking, and snapshots.
- **Cluster and Metadata** — Module foundations for cluster management and database metadata; complete cluster management and sharding remain areas of ongoing development.

## Architecture

AstraDB is organized as a multi-module Maven project. The modules separate shared types and protocols from SQL processing, storage, consensus, query coordination, execution, transactions, client tooling, testing, and benchmarks.

For a deeper explanation, see:

- [Architecture Overview](docs/architecture/overview.md)
- [Module Structure](docs/architecture/module-structure.md)

## Technology Stack

| Technology     | Purpose                                          |
| -------------- | ------------------------------------------------ |
| Java 21        | Core implementation                              |
| Apache Maven   | Multi-module build system                        |
| Apache Calcite | SQL parsing, validation, and relational planning |
| RocksDB        | Persistent storage engine                        |
| Spring Boot    | Application runtime and REST API                 |
| Raft           | Distributed consensus primitives                 |
| Docker         | Containerization                                 |
| GitHub Actions | Continuous integration and image publishing      |

## Getting Started

### Prerequisites

- Java 21 or later
- Git
- Docker and Docker Compose (for containerized execution)

### Clone the Repository

```bash
git clone https://github.com/yashdotdev13/AstraDB.git
cd AstraDB
```

### Build and Test

The project includes a Maven Wrapper.

On Linux or macOS:

```bash
./mvnw clean verify
```

On Windows PowerShell:

```powershell
.\mvnw.cmd clean verify
```

With locally installed Maven:

```bash
mvn clean verify
```

See [Build and Test](docs/getting-started/build-and-test.md) for focused module builds and test commands.

## Docker Deployment

AstraDB supports containerized execution using Docker and Docker Compose.

Build and start the application:

```bash
docker compose up -d --build
```

Check container logs:

```bash
docker compose logs -f astradb
```

Check application health:

```bash
curl http://localhost:8081/actuator/health
```

Stop the application:

```bash
docker compose down
```

Docker Compose uses a persistent volume for database storage, so data is retained across container restarts.

### Published Docker Image

AstraDB images are published to GitHub Container Registry.

```bash
docker pull ghcr.io/yashdotdev13/astradb:v0.1.0-alpha.1
```

See the [GitHub Container Registry package](https://github.com/yashdotdev13/AstraDB/pkgs/container/astradb).

## SQL API

AstraDB exposes a REST endpoint for SQL execution:

```http
POST /api/v1/sql/execute
```

Example request:

```bash
curl -X POST http://localhost:8081/api/v1/sql/execute \
  -H "Content-Type: application/json" \
  -d '{"sql":"SELECT * FROM users"}'
```

Example INSERT:

```sql
INSERT INTO users (id, name, age)
VALUES (1, 'Yash', 21);
```

Example SELECT:

```sql
SELECT * FROM users;
```

The current runtime supports a defined `users` table schema and a subset of SQL operations. SQL support and runtime integration are actively evolving.

See the [SQL API Guide](docs/sql/sql-api.md) for request formats, supported operations, and examples.

## Documentation

The full documentation index is available at [**docs/README.md**](docs/README.md).

Key topics:

- [Quick Start](docs/getting-started/quick-start.md)
- [Getting Started](docs/getting-started/prerequisites.md)
- [Build and Test](docs/getting-started/build-and-test.md)
- [Architecture](docs/architecture/overview.md)
- [Module Structure](docs/architecture/module-structure.md)
- [Storage Engine](docs/storage/storage-engine.md)
- [Write-Ahead Log](docs/storage/write-ahead-log.md)
- [Transactions and MVCC](docs/transactions/transaction-lifecycle.md)
- [SQL Processing](docs/sql/sql-processing.md)
- [SQL API](docs/sql/sql-api.md)
- [Logical Planning](docs/sql/logical-planning.md)
- [Physical Execution](docs/sql/physical-execution.md)
- [Query Optimization](docs/query-optimization/overview.md)
- [Raft Consensus](docs/distributed/raft-consensus.md)
- [Replication](docs/distributed/replication.md)
- [Sharding Design and Status](docs/distributed/sharding.md)
- [JOIN Benchmarks](docs/benchmarks/join-benchmarks.md)
- [Development Roadmap](docs/development/roadmap.md)

## Benchmarks

The repository includes JOIN operator benchmarks comparing Hash Join and Nested Loop Join under several data distributions and input sizes.

See the [JOIN Benchmark Report](docs/benchmarks/join-benchmarks.md) for methodology, results, and reproduction instructions.

Benchmark results describe the tested operator workloads; they should not be interpreted as end-to-end SQL throughput or production performance guarantees.

## Project Status

AstraDB is a work in progress.

SQL planning, physical execution, transactional storage, MVCC, and Raft-related components are represented in the codebase, but their integration and operational completeness vary.

The current SQL runtime is single-node. Full cluster management, production-grade distributed SQL execution, replicated SQL writes, and sharding should not be assumed to be complete.

Consult the [Development Roadmap](docs/development/roadmap.md) for current engineering priorities and planned work. Implementation details and interfaces may change as development progresses.

## Contributing

Contributions, bug reports, feature suggestions, and discussions are welcome.

If you are interested in contributing:

1. Explore the existing [documentation](docs/README.md).
2. Check the [open issues](https://github.com/yashdotdev13/AstraDB/issues).
3. Discuss substantial changes before starting implementation.
4. Submit a pull request with relevant tests and documentation updates.

Please read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting a contribution.

## License

AstraDB is licensed under the [Apache License 2.0](LICENSE).

---

\<div align="center">
&#x20; \<p>\<strong>Building AstraDB, one database component at a time.\</strong>\</p>
&#x20; \<p>Made with Java and a passion for database engineering.\</p>
\</div>
