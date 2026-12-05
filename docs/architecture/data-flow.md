# SQL Request Data Flow

This document describes the conceptual path of a SQL request through
AstraDB's modules, based on the current module boundaries and
implementation areas.

> **Scope note:** This is a component-level architecture view, not a
> claim that every route shown is fully integrated into a production
> server workflow. Exact runtime behavior should be verified against the
> current node, coordinator, planner, executor, transaction, and storage
> implementations. The root Maven POM and module POMs establish module
> dependencies; they do not, by themselves, prove a complete end-to-end
> request path.

## 1. Overview

A database request can be understood as a sequence of responsibilities:

1.  A client or command-line application submits a request through the
    client/protocol boundary.
2.  The node/application layer provides the server-side entry point.
3.  Query coordination connects SQL planning and execution components.
4.  SQL planning parses and prepares the relational operation.
5.  Physical planning translates the logical representation into
    executable operators.
6.  The query executor runs the physical operators.
7.  Execution interacts with transaction and storage functionality as
    required by the operation.
8.  A result or operation outcome is returned through the relevant
    application/client boundary.

The exact path depends on the entry point and the feature being
exercised. For example, a direct module-level test may construct a
planner or executor without starting the node application.

## 2. Component-Level Flow

``` mermaid
flowchart TD
    Client["AstraDB Client / CLI"]
    Protocol["Protocol Boundary"]
    Node["AstraDB Node"]
    Coordinator["Query Coordinator"]
    Planner["SQL Planner"]
    Physical["Physical Plan Translation"]
    Executor["Query Executor"]
    Transaction["Transaction Module"]
    Storage["Storage Engine"]
    Result["Result / Operation Outcome"]

    Client --> Protocol
    Protocol --> Node
    Node --> Coordinator
    Coordinator --> Planner
    Planner --> Physical
    Physical --> Executor
    Executor --> Transaction
    Executor --> Storage
    Transaction --> Storage
    Executor --> Result
    Result --> Coordinator
    Coordinator --> Node
    Node --> Protocol
    Protocol --> Client
```

This diagram is a conceptual responsibility flow. It should not be read
as a verified call graph for every request type.

## 3. Step-by-Step Responsibilities

### Step 1: Client and CLI

The application-facing client modules are:

-   `astra-client` --- Java client-facing functionality.
-   `astra-cli` --- command-line functionality layered on
    `astra-client`.

The client POM depends on `astra-common` and `astra-protocol`. The CLI
POM depends on `astra-client`.

These module relationships establish the intended client/protocol
boundary. The exact request methods and supported command set should be
documented from their implementation.

### Step 2: Protocol Boundary

`astra-protocol` contains protocol-related contracts and gRPC
dependencies:

-   gRPC Netty shaded transport
-   gRPC Protobuf
-   gRPC stub

It also depends on `astra-common`.

The protocol module provides the communication-related types and
functionality used by other modules. A complete transport path should be
confirmed from the relevant service and client implementations.

### Step 3: Node Application

`astra-node` is the server-node application module. Its POM includes
Spring Boot Web, Actuator, and Validation, and declares dependencies on
storage, Raft, protocol, metadata, cluster, query executor, transaction,
and common modules.

This makes the node a natural application-level integration boundary.
Its POM alone does not establish the exact sequence of calls for each
SQL operation.

### Step 4: Query Coordination

`astra-query-coordinator` depends on:

-   `astra-sql`
-   `astra-cluster`
-   `astra-protocol`
-   `astra-query-executor`
-   `astra-common`

Its role is to coordinate query-related work across planning, execution,
and the other relevant system boundaries.

For a specific request path, inspect the coordinator implementation to
determine how it invokes planning and execution and how it handles
errors and results.

### Step 5: SQL Parsing and Logical Planning

`astra-sql` integrates Apache Calcite and contains SQL planning
abstractions.

At a conceptual level, SQL processing separates the statement's logical
meaning from the physical algorithms that will execute it.

For example:

``` sql
SELECT c.name, o.total
FROM customers c
JOIN orders o ON c.id = o.customer_id
WHERE c.status = 'ACTIVE';
```

The planning layer is responsible for representing and preparing the
relational operations expressed by the statement. The exact parser,
validator, schema setup, and logical optimization steps should be
described in the SQL-specific documentation based on their
implementation.

### Step 6: Physical Plan Translation

The physical planning boundary translates supported logical operations
into executable physical operators.

A physical plan may select different algorithms for the same logical
operation. For example, an eligible inner equi-join may use a Hash Join,
while other join shapes may use a Nested Loop Join.

AstraDB's current join-strategy selection is limited to supported query
shapes and available statistics. It should not be described as a general
optimizer capable of choosing among all physical algorithms for
arbitrary SQL plans.

### Step 7: Physical Query Execution

`astra-query-executor` owns physical execution functionality and depends
on SQL, storage, protocol, transaction, and common modules.

The current implementation includes:

-   Nested Loop Join
-   Hash Join

The executor evaluates physical operators and obtains or modifies data
through the relevant storage and transaction abstractions.

The exact set of supported operators should be documented in
`physical-execution.md` and kept synchronized with the source tree.

### Step 8: Transaction and Storage Interaction

`astra-transaction` depends on storage, Raft, metadata, and common
modules. `astra-storage` depends on common and RocksDB JNI.

These are separate responsibilities:

-   Storage provides persistence-related functionality.
-   Transaction management coordinates transactional behavior and
    storage interaction.

For read and write operations, the precise transaction lifecycle,
visibility rules, commit behavior, and recovery guarantees must be
described from the implementation. Do not infer isolation or durability
guarantees from module names alone.

### Step 9: Returning the Outcome

After execution, the relevant result or operation outcome must travel
back through the application-facing components to the caller.

The exact result representation, protocol serialization, error mapping,
and client API depend on the current implementation. Those details
belong in the protocol, client, and SQL processing documentation once
verified.

## 4. Read Path and Write Path

Read and write requests share some architectural components but can have
different execution and transaction behavior.

### Read path (conceptual)

``` mermaid
flowchart LR
    Request["SELECT request"] --> Plan["Parse and plan"]
    Plan --> Physical["Build physical plan"]
    Physical --> Execute["Execute operators"]
    Execute --> Read["Read through storage/transaction abstractions"]
    Read --> Rows["Produce result rows"]
```

### Write path (conceptual)

``` mermaid
flowchart LR
    Request["DML request"] --> Plan["Parse and plan"]
    Plan --> Physical["Build physical operation"]
    Physical --> Execute["Execute write operation"]
    Execute --> Transaction["Transaction handling"]
    Transaction --> Storage["Storage changes"]
    Storage --> Outcome["Operation outcome"]
```

These diagrams describe broad responsibilities only. They do not assert
a specific commit protocol, atomicity guarantee, or automatic
statistics-refresh behavior.

## 5. Where to Look in the Codebase

When tracing a real request, start from the entry point and follow
actual method calls:

  -----------------------------------------------------------------------
Concern                             Module
  ----------------------------------- -----------------------------------
Java client API                     `astra-client`

CLI entry point                     `astra-cli`

gRPC/protocol contracts             `astra-protocol`

Server application                  `astra-node`

Query coordination                  `astra-query-coordinator`

SQL parsing and planning            `astra-sql`

Physical operators and translation  `astra-query-executor`

Transaction lifecycle               `astra-transaction`

Persistence                         `astra-storage`

Cluster and consensus integration   `astra-cluster`, `astra-raft`,
`astra-metadata`
  -----------------------------------------------------------------------

Useful repository exploration commands from the project root:

``` powershell
Get-ChildItem -Directory
Get-ChildItem -Recurse -Filter *.java astra-node
Get-ChildItem -Recurse -Filter *.java astra-query-coordinator
Get-ChildItem -Recurse -Filter *.java astra-sql
Get-ChildItem -Recurse -Filter *.java astra-query-executor
```

To search for a class or method name in source files, use:

``` powershell
Get-ChildItem -Recurse -Filter *.java |
    Select-String -Pattern "SqlExecutionCoordinator|PhysicalPlanTranslator"
```

Replace the search terms with the actual class or method being traced.

## 6. Important Architectural Distinctions

Keep these concepts separate when reading or extending the codebase:

-   **Logical plan vs. physical plan:** the logical plan describes
    relational operations; the physical plan selects executable
    algorithms.
-   **Coordinator vs. executor:** coordination manages query workflow;
    the executor runs physical operators.
-   **Storage vs. transaction manager:** persistence primitives are
    distinct from transaction lifecycle and visibility.
-   **Module dependency vs. runtime call:** a Maven dependency allows
    compile-time use; it does not prove that a particular method is
    called at runtime.
-   **Module existence vs. feature completeness:** a module may provide
    foundations while end-to-end integration remains under development.

## 7. Related Documentation

-   [Architecture Overview](overview.md)
-   [Module Structure](module-structure.md)
-   [SQL Processing](../sql/sql-processing.md)
-   [Logical Planning](../sql/logical-planning.md)
-   [Physical Execution](../sql/physical-execution.md)
-   [Transaction Lifecycle](../transactions/transaction-lifecycle.md)
-   [Storage Engine](../storage/storage-engine.md)
