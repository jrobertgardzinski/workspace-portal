package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.config.ErasureTolerance;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.purge.PurgeRule;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static com.jrobertgardzinski.memes.orchestration.MemesWorld.ALICE;
import static com.jrobertgardzinski.memes.orchestration.MemesWorld.MEME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * Every read of this service runs in a read-only transaction and writes nothing: on the in-memory
 * database a write inside one is refused outright, so a read that wrote would fail here, and the
 * world is compared before and after for good measure.
 */
@Epic("Scenario")
@Feature("Reads write nothing")
class ReadOnlyScenariosTest {

    private record Read<I, O>(String name, ReadOnly<I, O> scenario, I input) {
    }

    @TestFactory
    Stream<DynamicTest> every_read_writes_nothing() {
        MemesWorld world = new MemesWorld();
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);
        List<Read<?, ?>> reads = List.of(
                new Read<>("the wall", new ShowGallery(world.memes, world.tags, world.flags),
                        new ShowGallery.Input(Optional::empty, 0, 50)),
                new Read<>("the wall by tag", new ShowGallery(world.memes, world.tags, world.flags),
                        new ShowGallery.Input(() -> Optional.of(Tag.of("cats")), 0, 50)),
                new Read<>("one meme's facts", new ViewMeme(world.memes, world.flags),
                        new ViewMeme.Input(MEME, Optional.of(ALICE))),
                new Read<>("a meme's tally", new ShowMemeVote(world.memes, world.votes),
                        new ShowMemeVote.Input(MEME, Optional.of(ALICE))),
                new Read<>("named scores", new ShowMemeScores(world.memes, world.votes),
                        new ShowMemeScores.Input(List.of(MEME, "ghost"))),
                new Read<>("the hot page", new RankMemes(world.votes, clock), new RankMemes.Input()),
                new Read<>("a meme's tags", new ShowMemeTags(world.tags), new ShowMemeTags.Input(MEME)),
                new Read<>("the dial", new ShowPurgePolicy(world.override, new PurgeRule.Delete()),
                        new ShowPurgePolicy.Input(true)),
                new Read<>("the erasure backlog", new WatchErasureBacklog(world.memes,
                        new ErasureTolerance(Duration.ofMinutes(30)), observation -> { }, clock),
                        new WatchErasureBacklog.Input()));
        return reads.stream().map(read -> dynamicTest(read.name(), () -> {
            Object before = world.state();
            int commits = world.database.commits();

            run(new OrchestrationRunner(world.database), read);

            assertEquals(before, world.state(), read.name() + " changed the world");
            assertEquals(commits + 1, world.database.commits(), read.name() + " is one transaction");
        }));
    }

    private static <I, O> O run(OrchestrationRunner runner, Read<I, O> read) {
        return runner.run(read.scenario(), read.input());
    }
}
