# Contributing to AstraDB

Thank you for your interest in contributing to AstraDB! Contributions of
all sizes are welcome, including bug fixes, tests, documentation
improvements, performance work, and design discussions.

AstraDB is an evolving Java database project. Before starting a
substantial change, please review the existing documentation and discuss
significant design changes with the maintainers.

## Table of Contents

-   [Getting Started](#getting-started)
-   [Finding or Proposing Work](#finding-or-proposing-work)
-   [Development Setup](#development-setup)
-   [Making Changes](#making-changes)
-   [Testing and Verification](#testing-and-verification)
-   [Pull Request Guidelines](#pull-request-guidelines)
-   [Documentation Contributions](#documentation-contributions)
-   [Reporting Bugs](#reporting-bugs)
-   [Security Issues](#security-issues)

## Getting Started

Before contributing:

1.  Read the [README](README.md) to understand the project.
2.  Browse the [documentation index](docs/README.md).
3.  Review the [architecture overview](docs/architecture/overview.md)
    and [module structure](docs/architecture/module-structure.md).
4.  Check the [development roadmap](docs/development/roadmap.md) to
    understand current priorities.
5.  Search existing issues and pull requests to avoid duplicating work.

For local environment requirements and setup instructions, see:

-   [Prerequisites](docs/getting-started/prerequisites.md)
-   [Local Development](docs/getting-started/local-development.md)
-   [Build and Test](docs/getting-started/build-and-test.md)

## Finding or Proposing Work

Good areas for contributions include:

-   Correctness fixes and regression tests.
-   SQL parsing, planning, optimization, and execution.
-   Storage, WAL, transaction, and MVCC behavior.
-   Raft and replication correctness.
-   Performance improvements backed by reproducible benchmarks.
-   Documentation, examples, and developer tooling.

For a small, well-scoped bug fix, you can generally open a pull request
with a clear explanation and regression test.

For larger changes---especially changes to public interfaces,
transaction semantics, storage formats, query planning, or distributed
protocols---open an issue or discussion first. Describe the problem,
proposed approach, alternatives, and compatibility implications. Wait
for feedback before investing in a large implementation.

Please do not assume that a component described in a design document is
fully implemented. Check the current source and tests before building on
it.

## Development Setup

### Requirements

-   JDK 21.
-   Git.
-   The repository's Maven Wrapper (`mvnw` / `mvnw.cmd`).

An IDE such as IntelliJ IDEA or Eclipse is optional.

### Fork and clone

1.  Fork the repository on GitHub.
2.  Clone your fork:

``` bash
git clone https://github.com/<your-github-username>/AstraDB.git
cd AstraDB
```

3.  Add the upstream repository:

``` bash
git remote add upstream https://github.com/yashdotdev13/AstraDB.git
```

4.  Create a branch for your change:

``` bash
git switch -c fix/short-description
```

Use a descriptive branch name. Examples:

-   `fix/mvcc-visibility`
-   `feat/sql-join-support`
-   `test/wal-recovery`
-   `docs/update-storage-guide`

If the repository's default branch changes, use that branch as the base
for your work.

## Making Changes

### Keep changes focused

-   Prefer small, reviewable pull requests.
-   Avoid unrelated refactoring in a bug-fix pull request.
-   Follow the existing package structure, naming conventions, and
    patterns in the module you are changing.
-   Preserve existing behavior unless the change intentionally modifies
    it.
-   Consider backward compatibility when changing public APIs or
    serialized data formats.
-   Do not introduce a new dependency unless it is justified by the
    change.

### Respect module boundaries

AstraDB is a multi-module Maven project. Before editing code, identify
which module owns the behavior and review its dependencies.

-   Keep shared types and contracts in the appropriate shared modules.
-   Keep SQL planning concerns separate from physical execution
    concerns.
-   Keep physical operator and execution-strategy decisions in the
    query-execution layer.
-   Avoid introducing dependency cycles between modules.

If a change crosses module boundaries, explain why each affected module
needs to change.

### Code quality

-   Use Java 21-compatible language and APIs.
-   Follow the formatting and conventions already used in the
    surrounding code.
-   Prefer clear names and small methods with well-defined
    responsibilities.
-   Handle exceptional and boundary conditions explicitly.
-   Avoid swallowing exceptions or adding broad catch blocks without a
    clear recovery strategy.
-   Add comments to explain non-obvious decisions, not to restate the
    code.
-   Do not commit generated build output, IDE metadata, local database
    files, or temporary benchmark artifacts unless they are
    intentionally part of the change.

## Testing and Verification

Tests are an important part of every code contribution.

Run the full verification build from the repository root before
submitting a pull request:

``` bash
./mvnw clean verify
```

On Windows PowerShell:

``` powershell
.\mvnw.cmd clean verify
```

You can also use a locally installed Maven:

``` bash
mvn clean verify
```

For faster iteration, run tests for the affected module. For example:

``` bash
./mvnw -pl astra-query-executor -am test
```

On Windows PowerShell:

``` powershell
.\mvnw.cmd -pl astra-query-executor -am test
```

Replace the module name with the module you changed.

### Test expectations

-   Add a regression test for each bug fix where practical.
-   Add unit tests for new logic and boundary conditions.
-   Add integration tests when behavior depends on multiple components
    working together.
-   Keep tests deterministic and independent of machine-specific paths
    or local state.
-   For storage and transaction changes, consider restart, recovery,
    rollback, and concurrent-access scenarios where relevant.
-   For distributed changes, cover message handling, term changes,
    failure paths, and replication consistency where relevant.
-   For performance changes, provide reproducible benchmark methodology
    and compare equivalent workloads.

If a test cannot be run, state that clearly in the pull request and
explain why. Do not report a test as passing unless it was actually
executed successfully.

## Pull Request Guidelines

Before opening a pull request:

1.  Ensure your branch is based on the current target branch.
2.  Review your changes:

``` bash
git status
git diff --check
git diff
```

3.  Run relevant tests and, where practical, the full verification
    build.
4.  Remove unrelated changes and generated files.
5.  Confirm that documentation is updated when behavior or developer
    workflows change.

### Pull request description

A useful pull request description should include:

-   **Summary:** What changed?
-   **Motivation:** Why is the change needed?
-   **Implementation:** How does the change work?
-   **Testing:** Which commands or tests were run, and what were the
    results?
-   **Compatibility:** Are there API, storage-format, protocol, or
    behavior changes?
-   **Related issue:** Link the issue or discussion, if one exists.

For non-trivial changes, include design trade-offs and known
limitations. Add logs, benchmark results, or diagrams when they help
reviewers understand the change. Do not include secrets, credentials, or
private user data in logs or screenshots.

### Review process

-   Be open to review feedback and explain design choices
    constructively.
-   Make requested changes in follow-up commits or as otherwise agreed
    with the maintainers.
-   Keep the pull request focused as its scope evolves.
-   Do not mark unresolved review discussions as resolved unless the
    concern has been addressed or the reviewer agrees.

A pull request may be revised, deferred, or declined if its scope,
design, tests, or compatibility impact need further work.

## Documentation Contributions

Documentation is part of the project, not an afterthought.

When changing implementation:

1.  Update the relevant page under `docs/`.
2.  Update `docs/README.md` if pages are added, removed, or renamed.
3.  Update the root `README.md` if the project overview, capabilities,
    or primary entry points change.
4.  Distinguish implemented behavior from partial support and proposed
    designs.
5.  Verify relative links and code examples.

Prefer documenting observable behavior and current implementation over
describing intended behavior as if it already exists.

## Reporting Bugs

When opening a bug report, include as much of the following as possible:

-   A clear, specific title.
-   The affected module and relevant version or commit.
-   JDK and operating-system details.
-   Exact steps to reproduce the issue.
-   Expected behavior and actual behavior.
-   Relevant exception messages, stack traces, or logs.
-   A minimal test case or sample input, if possible.

Remove credentials, access tokens, personal information, and other
sensitive data before sharing logs or configuration.

## Security Issues

Please do not disclose exploitable security vulnerabilities in a public
issue or pull request. Report them privately to the repository
maintainer through an appropriate private GitHub contact channel.
Include reproduction details and potential impact, but do not publish
exploit details before a fix or coordinated disclosure.

## Thank You

Every thoughtful contribution helps improve AstraDB. Thank you for
taking the time to make the project better!
