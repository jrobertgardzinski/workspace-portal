package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.PurgePolicyOverride;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.purge.PurgeRule;

import java.util.Optional;

/** What an administrator sees of the dial: the rule in force, where it comes from, and the default. */
public final class ShowPurgePolicy extends ReadOnly<ShowPurgePolicy.Input, ShowPurgePolicy.Result> {

    public record Input(boolean callerIsAdmin) {
    }

    public sealed interface Result {

        /** @param overridden whether {@code effective} is an administrator's override, not the default */
        record Policy(PurgeRule effective, boolean overridden, PurgeRule deploymentDefault) implements Result {
        }

        record NotAnAdmin() implements Result {
        }
    }

    private final PurgePolicyOverride override;
    private final PurgeRule deploymentDefault;

    public ShowPurgePolicy(PurgePolicyOverride override, PurgeRule deploymentDefault) {
        this.override = override;
        this.deploymentDefault = deploymentDefault;
    }

    @Override
    protected Result execute(Input input) {
        if (!input.callerIsAdmin()) {
            return new Result.NotAnAdmin();
        }
        Optional<PurgeRule> overridden = override.current();
        return new Result.Policy(overridden.orElse(deploymentDefault), overridden.isPresent(),
                deploymentDefault);
    }
}
