package com.jrobertgardzinski.memes.application;

import com.jrobertgardzinski.memes.orchestration.ClearPurgePolicy;
import com.jrobertgardzinski.memes.orchestration.SetPurgePolicy;
import com.jrobertgardzinski.memes.orchestration.ShowPurgePolicy;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.purge.PurgeRule;

import java.util.Optional;

/** The bridge for the administrators' dial: what becomes of a leaver's memes when they said nothing. */
public final class PurgePolicyService {

    private final OrchestrationRunner runner;
    private final ShowPurgePolicy showPurgePolicy;
    private final SetPurgePolicy setPurgePolicy;
    private final ClearPurgePolicy clearPurgePolicy;

    public PurgePolicyService(OrchestrationRunner runner, ShowPurgePolicy showPurgePolicy,
                              SetPurgePolicy setPurgePolicy, ClearPurgePolicy clearPurgePolicy) {
        this.runner = runner;
        this.showPurgePolicy = showPurgePolicy;
        this.setPurgePolicy = setPurgePolicy;
        this.clearPurgePolicy = clearPurgePolicy;
    }

    public ShowPurgePolicy.Result current(boolean callerIsAdmin) {
        return runner.run(
                showPurgePolicy,
                new ShowPurgePolicy.Input(
                        callerIsAdmin));
    }

    /** @param rule the rule as the administrator spelt it, when they sent one; text that names no rule is refused by name */
    public SetPurgePolicy.Result set(Optional<String> rule, String caller, boolean callerIsAdmin) {
        return runner.run(
                setPurgePolicy,
                new SetPurgePolicy.Input(
                        () -> rule.filter(text -> !text.isBlank()).map(PurgeRule::parse),
                        caller,
                        callerIsAdmin));
    }

    public ClearPurgePolicy.Result clear(String caller, boolean callerIsAdmin) {
        return runner.run(
                clearPurgePolicy,
                new ClearPurgePolicy.Input(
                        caller,
                        callerIsAdmin));
    }
}
