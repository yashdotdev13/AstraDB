package io.astradb.queryexecutor.plan;

import io.astradb.sql.planning.estimation.CostEstimate;
import io.astradb.sql.planning.estimation.CostModel;
import java.util.Objects;

/**
 * Selects the physical join strategy with the lowest estimated weighted cost.
 *
 * <p>This selector compares strategies that are already known to be supported for the requested
 * join. Join eligibility, such as INNER equi-join support, must be checked by the caller.
 */
public final class JoinStrategySelector {

  private final CostModel costModel;

  /** Creates a selector using the default cost model. */
  public JoinStrategySelector() {
    this(new CostModel());
  }

  /**
   * Creates a selector with a custom cost model.
   *
   * @param costModel cost model used to compare strategies
   */
  public JoinStrategySelector(CostModel costModel) {
    this.costModel = Objects.requireNonNull(costModel, "Cost model must not be null");
  }

  /**
   * Selects the cheaper strategy using the estimated CPU and memory costs.
   *
   * <p>Hash Join is preferred when both strategies have equal weighted costs.
   *
   * @param hashJoinEstimate estimated Hash Join cost
   * @param nestedLoopEstimate estimated Nested Loop Join cost
   * @return selected physical join strategy
   */
  public JoinStrategy select(CostEstimate hashJoinEstimate, CostEstimate nestedLoopEstimate) {

    Objects.requireNonNull(hashJoinEstimate, "Hash join estimate must not be null");
    Objects.requireNonNull(nestedLoopEstimate, "Nested loop estimate must not be null");

    double hashJoinCost = costModel.calculateCost(hashJoinEstimate);
    double nestedLoopCost = costModel.calculateCost(nestedLoopEstimate);

    return hashJoinCost <= nestedLoopCost ? JoinStrategy.HASH_JOIN : JoinStrategy.NESTED_LOOP_JOIN;
  }
}
