package com.jrobertgardzinski.collections.application;

import com.jrobertgardzinski.collections.domain.Observation;
import com.jrobertgardzinski.collections.orchestration.WatchErasureBacklog;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;

/** The bridge for the clock: how many leavers' references have waited too long for their closure. */
public final class ErasureBacklogService {

    private final OrchestrationRunner runner;
    private final WatchErasureBacklog watchErasureBacklog;

    public ErasureBacklogService(OrchestrationRunner runner, WatchErasureBacklog watchErasureBacklog) {
        this.runner = runner;
        this.watchErasureBacklog = watchErasureBacklog;
    }

    public Observation.ErasureBacklog watch() {
        return runner.run(
                watchErasureBacklog,
                new WatchErasureBacklog.Input());
    }
}
