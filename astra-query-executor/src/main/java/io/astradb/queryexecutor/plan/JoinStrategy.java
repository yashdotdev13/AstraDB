package io.astradb.queryexecutor.plan;

/** Physical execution strategies supported for join operations. */
public enum JoinStrategy {
  HASH_JOIN,
  NESTED_LOOP_JOIN
}
