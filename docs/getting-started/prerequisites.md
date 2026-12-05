# Prerequisites

This page lists the tools and environment needed to work with AstraDB.

AstraDB is a Java-based Maven project. The repository targets **Java
21** and includes a Maven Wrapper so contributors can run Maven tasks
without installing Maven globally.

## Required Software

### 1. Java Development Kit (JDK) 21

Install a JDK that supports Java 21.

A JDK is required because AstraDB is built from Java source code and the
Maven build runs on the Java platform.

Verify your installation:

``` powershell
java -version
javac -version
```

Both commands should report a Java 21 installation.

If multiple JDK versions are installed, make sure the `JAVA_HOME`
environment variable and `PATH` resolve to the intended JDK when running
the build.

### 2. Git

Git is required to clone the repository, create branches, and manage
changes.

Verify the installation:

``` powershell
git --version
```

### 3. Terminal

Use a terminal to run Git and Maven Wrapper commands.

Examples:

-   Windows: PowerShell
-   Linux: a shell such as Bash
-   macOS: Terminal

## Maven

AstraDB includes the Maven Wrapper:

-   Windows: `mvnw.cmd`
-   Linux/macOS: `mvnw`

You do not need a separate global Maven installation for the standard
project build. The wrapper downloads and uses the Maven distribution
configured by the repository.

Run the wrapper from the repository root.

Windows PowerShell:

``` powershell
.\mvnw.cmd --version
```

Linux/macOS:

``` bash
./mvnw --version
```

## Recommended Tools

These tools are useful but are not required just to build the project:

-   **IntelliJ IDEA** or another Java IDE for code navigation, editing,
    and debugging.
-   **A Git client** if you prefer a graphical interface for reviewing
    changes.
-   **Docker** when working on development workflows or tests that
    explicitly require containerized services. Check the relevant test
    instructions before assuming Docker is needed.

## Verify the Environment

After cloning the repository, open a terminal in the AstraDB project
root and run:

Windows PowerShell:

``` powershell
java -version
git --version
.\mvnw.cmd --version
```

Linux/macOS:

``` bash
java -version
git --version
./mvnw --version
```

If these commands work and Java reports version 21, the basic
development environment is ready.

## Notes

-   Use the Java version specified by the project rather than assuming
    the newest installed JDK is compatible.
-   Prefer the repository's Maven Wrapper over a globally installed
    Maven version to keep builds consistent.
-   Additional tools may be needed for specific modules, integration
    tests, or infrastructure-related development. Those requirements
    should be documented alongside the relevant workflow.
