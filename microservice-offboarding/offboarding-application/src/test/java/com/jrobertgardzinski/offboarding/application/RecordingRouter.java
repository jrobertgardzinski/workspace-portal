package com.jrobertgardzinski.offboarding.application;

import java.util.List;

/**
 * The router as the tests here drive it: every call answers with what the case SAID during it, in
 * the order it was said — what {@code handle} and {@code sweepOverdue} themselves answered until
 * 2026-11-28, when the saying moved into the scenarios' transactions and the router stopped
 * answering anything. The tests kept their shape; only where the words come from changed.
 *
 * <p>Built by {@link Routers#recording}, over a {@link RenderingAnnouncer} that writes into this
 * class's list.
 */
public final class RecordingRouter {

    private final List<SagaMessage> said;
    private final EventsRouter router;

    RecordingRouter(List<SagaMessage> said, EventsRouter router) {
        this.said = said;
        this.router = router;
    }

    /** What the case said in answer to this one message. */
    public List<SagaMessage> handle(Source source, String payload) {
        int before = said.size();
        router.handle(source, payload);
        return List.copyOf(said.subList(before, said.size()));
    }

    /** What the case said during this one sweep. */
    public List<SagaMessage> sweepOverdue() {
        int before = said.size();
        router.sweepOverdue();
        return List.copyOf(said.subList(before, said.size()));
    }

    /** Everything said so far, by every call. */
    public List<SagaMessage> said() {
        return List.copyOf(said);
    }

    /** The router itself, for a caller that hands it to something else. */
    public EventsRouter router() {
        return router;
    }
}
