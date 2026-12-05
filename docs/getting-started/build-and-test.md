# Build and Test

This page describes the standard Maven build and test workflow for
AstraDB.

Run the commands from the repository root---the directory containing
`pom.xml` and `mvnw.cmd`.

## Build the Project

AstraDB uses Maven and includes the Maven Wrapper.

### Windows PowerShell

``` powershell
.\mvnw.cmd clean verify
```

### Linux or macOS

``` bash
./mvnw clean verify
```

The `clean` phase removes previous build output, while `verify` runs the
Maven lifecycle through the verification phase. This is the repository's
documented full-build command.

The first run may take longer because Maven may need to download
dependencies and plugins.

## Run Tests

To run the full project build and its configured tests, use:

### Windows PowerShell

``` powershell
.\mvnw.cmd clean verify
```

### Linux or macOS

``` bash
./mvnw clean verify
```

Maven builds the modules in the order defined by the parent project and
reports the result for each module in the reactor summary.

## Build or Test a Specific Module

For faster development, Maven can target a module. Use `-pl` to select
the module and `-am` to also build the modules it depends on.

For example, to verify `astra-query-executor` and its required project
modules:

### Windows PowerShell

``` powershell
.\mvnw.cmd -pl astra-query-executor -am clean verify
```

### Linux or macOS

``` bash
./mvnw -pl astra-query-executor -am clean verify
```

Replace `astra-query-executor` with the relevant module directory name
when working elsewhere in the project.

To run a specific test class in the selected module, use Maven's
Surefire `-Dtest` option:

``` powershell
.\mvnw.cmd -pl astra-query-executor -am -Dtest=JoinPhysicalPlanSelectionTest test
```

If the selected test depends on classes from other modules, include
`-am`. The example test class name is illustrative; replace it with the
test class you want to run.

## Review Test Results

Maven prints a summary at the end of the build. Check the reactor
summary and confirm that the build reports `BUILD SUCCESS`.

For test-level details, inspect the Surefire reports under the relevant
module's build output directory:

``` text
<module>/target/surefire-reports/
```

These reports contain the results and diagnostic output for tests
executed by Surefire.

If a build fails:

1.  Read the first compilation or test error in the Maven output.
2.  Identify the module where the failure occurred.
3.  Inspect the relevant test report under that module's
    `target/surefire-reports/` directory.
4.  Re-run the smallest relevant test or module build while
    investigating.
5.  Run the full verification command before submitting a change.

## Useful Commands

  -------------------------------------------------------------------------------------------------------------------------
Goal                                Windows PowerShell
  ----------------------------------- -------------------------------------------------------------------------------------
Show Maven Wrapper version          `.\mvnw.cmd --version`

Full clean verification             `.\mvnw.cmd clean verify`

Verify one module and its           `.\mvnw.cmd -pl astra-query-executor -am clean verify`
dependencies

Run one test class                  `.\mvnw.cmd -pl astra-query-executor -am -Dtest=JoinPhysicalPlanSelectionTest test`
-------------------------------------------------------------------------------------------------------------------------

## Before Submitting Changes

Before opening or updating a pull request:

-   Run the relevant focused tests while developing.
-   Run `.\mvnw.cmd clean verify` from the repository root.
-   Review the final Maven reactor summary.
-   Review `git diff` and ensure unrelated files are not included.

A successful build is useful evidence, but it does not by itself prove
that every behavior or deployment scenario has been tested.
