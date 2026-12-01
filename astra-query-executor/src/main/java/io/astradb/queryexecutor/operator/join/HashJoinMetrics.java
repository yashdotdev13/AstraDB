package io.astradb.queryexecutor.operator.join;

/**
 * Immutable snapshot of execution metrics collected by a HashJoinOperator.
 *
 * @param buildRowsRead total rows consumed from the build-side input
 * @param buildRowsIndexed build-side rows inserted into the hash table
 * @param distinctBuildKeys number of distinct keys in the hash table
 * @param probeRowsRead total rows consumed from the probe-side input
 * @param probeRowsWithMatches probe-side rows that found at least one match
 * @param outputRows total joined rows returned to the caller
 * @param completed whether the probe-side input was fully consumed
 */
public record HashJoinMetrics(
    long buildRowsRead,
    long buildRowsIndexed,
    long distinctBuildKeys,
    long probeRowsRead,
    long probeRowsWithMatches,
    long outputRows,
    boolean completed) {}
