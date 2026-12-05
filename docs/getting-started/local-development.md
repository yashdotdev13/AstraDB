# Local Development

This page describes a practical workflow for making changes to AstraDB
locally.

AstraDB is a multi-module Maven project. Work from the repository root
unless a command explicitly targets a module.

## 1. Clone the Repository

If you have not cloned AstraDB yet:

``` powershell
git clone https://github.com/yashdotdev13/AstraDB.git
cd AstraDB
```

If the repository is already present on your machine, open a terminal in
its root directory.

## 2. Check the Working Tree

Before making changes, inspect the current Git state:

``` powershell
git status
git branch --show-current
```

If you are switching between tasks, make sure existing uncommitted
changes are safe before changing branches.

## 3. Create a Feature Branch

Create a separate branch for each focused change:

``` powershell
git switch -c feat/short-description
```

Use a descriptive branch name that reflects the work. For example:

``` powershell
git switch -c feat/query-statistics
```

Choose a name appropriate to the actual task; the example is not a
required naming convention.

## 4. Open the Project in an IDE

Open the repository root---the directory containing the parent
`pom.xml`---in IntelliJ IDEA or another Java IDE.

Allow the IDE to import the Maven project and resolve its modules and
dependencies. If the IDE offers to use the Maven Wrapper, prefer it so
the IDE uses the Maven version configured by the repository.

Wait for indexing and dependency resolution to finish before diagnosing
unresolved imports.

## 5. Understand the Module Layout

AstraDB is organized as multiple Maven modules. Some important areas
include:

-   `astra-common` --- shared code used across modules.
-   `astra-protocol` --- protocol-related types and contracts.
-   `astra-sql` --- SQL planning and statistics contracts.
-   `astra-storage` --- storage implementation.
-   `astra-transaction` --- transaction-related functionality.
-   `astra-query-executor` --- physical query execution and
    execution-side optimization components.
-   `astra-node` --- node-level application and integration code.
-   `astra-client` and `astra-cli` --- client-facing and command-line
    modules.

The parent `pom.xml` is the source of truth for the complete module list
and Maven build configuration. Module responsibilities can evolve as the
project develops.

## 6. Make a Focused Change

Before editing:

1.  Locate the owning module and the relevant class or interface.
2.  Read nearby implementation and tests to understand existing
    conventions.
3.  Check module dependencies before introducing a new dependency.
4.  Keep the change focused on one behavior or concern.
5.  Add or update tests for the behavior being changed.

Avoid placing execution-specific behavior in lower-level modules when it
belongs in a higher-level module. Preserve the dependency direction
already established by the project.

## 7. Build and Test During Development

Run the smallest relevant test or module build first. For example:

``` powershell
.\mvnw.cmd -pl astra-query-executor -am test
```

Replace the module with the one relevant to your change.

For the complete build and test workflow, see [Build and
Test](build-and-test.md).

## 8. Review Your Changes

Before committing:

``` powershell
git status
git diff --check
git diff
```

Confirm that:

-   Only intended files changed.
-   No generated build output or local configuration was added
    accidentally.
-   Tests cover the behavior you changed.
-   Documentation is updated when behavior, architecture, or developer
    workflows change.

## 9. Commit Your Work

Use a concise commit message that describes the change:

``` powershell
git add <path-to-changed-files>
git commit -m "feat: describe the change"
```

Stage specific files where practical rather than blindly staging every
file.

## 10. Keep Your Branch Updated

Fetch the latest changes from the remote:

``` powershell
git fetch origin
```

Before rebasing or merging, check the repository's contribution workflow
and coordinate with any collaborators working on the same branch.

## Development Notes

-   Use the Maven Wrapper from the repository root.
-   Keep changes aligned with the existing module boundaries.
-   Prefer focused tests during development and run the full
    verification build before submitting a change.
-   Treat experimental or incomplete functionality as such in code,
    tests, and documentation.
