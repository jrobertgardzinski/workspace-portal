package com.jrobertgardzinski.memes.application;

import com.jrobertgardzinski.memes.domain.Observation;
import com.jrobertgardzinski.memes.orchestration.WatchErasureBacklog;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;

/** The bridge for the clock: how many leavers' memes have waited too long for their closure. */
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
