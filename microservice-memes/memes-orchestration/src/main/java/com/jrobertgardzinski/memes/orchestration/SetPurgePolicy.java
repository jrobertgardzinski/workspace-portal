package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.PurgePolicyOverride;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.purge.PurgeRule;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * An administrator overrides the deployment's default rule for what becomes of a leaver's memes
 * when the leaver stated none. Setting it is a decision about other people's content, which is why
 * the port keeps who made it.
 *
 * <p>All or nothing: the override and its audit trail are one write.
 */
public final class SetPurgePolicy extends AllOrNothing<SetPurgePolicy.Input, SetPurgePolicy.Result> {

    /**
     * @param rule          the rule as the administrator spelt it, or nothing when they sent none;
     *                      read only for an administrator
     * @param caller        who sets it, as the audit keeps it
     * @param callerIsAdmin whether the boundary found the ADMIN role on the caller
     */
    public record Input(Supplier<Optional<PurgeRule>> rule, String caller, boolean callerIsAdmin) {
    }

    public sealed interface Result {

        record Overridden(PurgeRule rule) implements Result {
        }

        /** No rule was sent, or a blank one. */
        record MissingRule() implements Result {
        }

        /** The text names no rule; {@code why} is the rule's own complaint. */
        record InvalidRule(String why) implements Result {
        }

        record NotAnAdmin() implements Result {
        }
    }

    private final PurgePolicyOverride override;

    public SetPurgePolicy(PurgePolicyOverride override) {
        this.override = override;
    }

    @Override
    protected Result execute(Input input) {
        if (!input.callerIsAdmin()) {
            return new Result.NotAnAdmin();
        }
        Optional<PurgeRule> rule;
        try {
            rule = input.rule().get();
        } catch (IllegalArgumentException invalid) {
            return new Result.InvalidRule(invalid.getMessage());
        }
        if (rule.isEmpty()) {
            return new Result.MissingRule();
        }
        override.set(rule.get(), input.caller());
        return new Result.Overridden(rule.get());
    }
}
