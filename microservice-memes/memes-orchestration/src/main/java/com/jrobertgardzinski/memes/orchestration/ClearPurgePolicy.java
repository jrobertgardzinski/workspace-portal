package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.PurgePolicyOverride;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.purge.PurgeRule;

/**
 * An administrator takes the override back, and the deployment's default rules again.
 *
 * <p>All or nothing: the clearing and its audit trail are one write.
 */
public final class ClearPurgePolicy extends AllOrNothing<ClearPurgePolicy.Input, ClearPurgePolicy.Result> {

    /** @param caller who clears it, as the audit keeps it */
    public record Input(String caller, boolean callerIsAdmin) {
    }

    public sealed interface Result {

        /** The override is gone; this is the rule in force again. */
        record Cleared(PurgeRule deploymentDefault) implements Result {
        }

        record NotAnAdmin() implements Result {
        }
    }

    private final PurgePolicyOverride override;
    private final PurgeRule deploymentDefault;

    public ClearPurgePolicy(PurgePolicyOverride override, PurgeRule deploymentDefault) {
        this.override = override;
        this.deploymentDefault = deploymentDefault;
    }

    @Override
    protected Result execute(Input input) {
        if (!input.callerIsAdmin()) {
            return new Result.NotAnAdmin();
        }
        override.clear(input.caller());
        return new Result.Cleared(deploymentDefault);
    }
}
