package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.config.ErasureTolerance;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.jrobertgardzinski.comments.orchestration.CommentsWorld.ALICE;
import static com.jrobertgardzinski.comments.orchestration.CommentsWorld.MEME;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every read of this service runs in a read-only transaction and writes nothing: on the in-memory
 * database a write inside one is refused outright, so a read that wrote would fail here, and the
 * world is compared before and after for good measure.
 */
@Epic("Scenario")
@Feature("Reads write nothing")
class ReadOnlyScenariosTest {

    private final CommentsWorld world = new CommentsWorld();
    private final OrchestrationRunner runner = new OrchestrationRunner(world.database);

    @Test
    @DisplayName("a page of a thread is one read-only transaction that changes nothing")
    void the_thread_is_read_only() {
        Object before = world.state();
        int commits = world.database.commits();

        ListComments.Page page = runner.run(new ListComments(world.comments, world.moderation, world.votes),
                new ListComments.Input(MEME, Optional.of(ALICE), 0, 50));

        assertEquals(1, page.comments().size());
        assertEquals(before, world.state());
        assertEquals(commits + 1, world.database.commits());
    }

    @Test
    @DisplayName("the erasure backlog is one read-only transaction that changes nothing")
    void the_backlog_is_read_only() {
        Object before = world.state();
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);

        runner.run(new WatchErasureBacklog(world.comments, new ErasureTolerance(Duration.ofMinutes(30)),
                observation -> { }, clock), new WatchErasureBacklog.Input());

        assertEquals(before, world.state());
    }
}
