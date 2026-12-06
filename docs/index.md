# AstraDB Documentation

Welcome to the official documentation for **AstraDB**, an evolving Java-based SQL database engine.

AstraDB brings together SQL processing, physical query execution, persistent storage, transaction management, query optimization, and distributed consensus components.

<div class="grid cards" markdown>

-   :material-rocket-launch: **Getting Started**

    ---

    Build AstraDB, start the application, and execute your first SQL queries.

    [:octicons-arrow-right-24: Quick Start](getting-started/quick-start.md)

-   :material-database: **Storage Engine**

    ---

    Explore RocksDB integration, write-ahead logging, and persistent storage.

    [:octicons-arrow-right-24: Storage Documentation](storage/storage-engine.md)

-   :material-code-braces: **SQL Engine**

    ---

    Understand SQL parsing, logical planning, physical operators, and execution.

    [:octicons-arrow-right-24: SQL Processing](sql/sql-processing.md)

-   :material-chart-line: **Query Optimization**

    ---

    Learn about statistics, cardinality estimation, cost models, and join strategies.

    [:octicons-arrow-right-24: Optimization Overview](query-optimization/overview.md)

-   :material-sync: **Distributed Systems**

    ---

    Explore Raft consensus, replication, and the planned sharding architecture.

    [:octicons-arrow-right-24: Raft Consensus](distributed/raft-consensus.md)

-   :material-source-branch: **Development**

    ---

    Follow the project roadmap and learn how to contribute.

    [:octicons-arrow-right-24: Development Roadmap](development/roadmap.md)

</div>

## Technology Stack

| Technology | Purpose |
|---|---|
| Java 21 | Core implementation |
| Apache Maven | Multi-module build |
| Apache Calcite | SQL parsing and relational planning |
| RocksDB | Persistent storage |
| Spring Boot | Application runtime and REST API |
| Raft | Distributed consensus primitives |
| Docker | Containerized execution |

## Project Status

AstraDB is under active development. Its SQL runtime currently operates as a single-node system. Raft-related components and distributed-system foundations are present, but complete distributed SQL execution, replicated SQL writes, cluster management, and sharding are not yet implemented end-to-end.

Documentation distinguishes implemented behavior from partial functionality and proposed designs.

## Useful Links

- [GitHub Repository](https://github.com/yashdotdev13/AstraDB)
- [Open Issues](https://github.com/yashdotdev13/AstraDB/issues)
- [Releases](https://github.com/yashdotdev13/AstraDB/releases)
- [Contributing Guide](https://github.com/yashdotdev13/AstraDB/blob/main/CONTRIBUTING.md)
