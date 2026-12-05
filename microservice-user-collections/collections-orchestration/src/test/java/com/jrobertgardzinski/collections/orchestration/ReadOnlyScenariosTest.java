package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.collections.config.ErasureTolerance;
import com.jrobertgardzinski.collections.domain.Observation;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.ALICE;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.FAVOURITES;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.SAVED;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every read of this service runs in a read-only transaction and writes nothing: on the in-memory
 * database a write inside one is refused outright, so a read that wrote would fail here, and the
 * world is compared before and after for good measure.
 */
@Epic("Scenario")
@Feature("Reads write nothing")
class ReadOnlyScenariosTest {

    private final CollectionsWorld world = new CollectionsWorld();
    private final OrchestrationRunner runner = new OrchestrationRunner(world.database);

    @Test
    @DisplayName("a listing is one read-only transaction that changes nothing")
    void the_listing_is_read_only() {
        Object before = world.state();
        int commits = world.database.commits();

        ListItems.Listing listing = runner.run(new ListItems(world.store), new ListItems.Input(ALICE, FAVOURITES));

        assertEquals(List.of(SAVED), listing.items());
        assertEquals(before, world.state());
        assertEquals(commits + 1, world.database.commits());
    }

    @Test
    @DisplayName("the erasure backlog is one read-only transaction that changes nothing")
    void the_backlog_is_read_only() {
        Object before = world.state();
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);

        Observation.ErasureBacklog backlog = runner.run(new WatchErasureBacklog(world.store,
                        new ErasureTolerance(Duration.ofMinutes(30)), Observations.<Observation>silent(), clock),
                new WatchErasureBacklog.Input());

        assertEquals(0, backlog.marked());
        assertEquals(before, world.state());
    }
}
