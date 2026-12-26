package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.AnyBroker;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.ContentFirstSaga;
import com.jrobertgardzinski.portal.lab.world.CollectionsPart;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.portal.lab.world.World.Checkpoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 2's checkpoint: design B on offboarding and the three content parts, identity played by
 * hand, asked what portal-specs' {@code ClosureUnderEveryArrangementTest} asks of the deployed
 * saga — on its seed, in every arrangement, under both contracts, a hundred seeds each. That test is
 * green in all thirty cells, so B must be too: a difference means the lab's wire has drifted from
 * the one portal-specs drives, and the plan stops (§6, stage 2).
 *
 * <p>The checkpoint is one-sided: it catches a difference that breaks the happy path, and nothing
 * else (plan §6). {@link #a_broken_mapping_goes_red()} shows it can go red at all.
 */
class CheckpointTest {

    static final String[] PARTS = {Parts.OFFBOARDING, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS};
    static final int SEEDS = 100;

    static Stream<Arguments> everyArrangementUnderEveryContract() {
        int arrangements = (int) Architecture.everyArrangement(PARTS).count();
        return IntStream.rangeClosed(1, arrangements).boxed().flatMap(arrangement ->
                Stream.of(World.Contract.values()).map(contract -> Arguments.of(arrangement, contract)));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyArrangementUnderEveryContract")
    @DisplayName("the leaver's content goes from every part, nobody else's does, and identity hears the portal is clean")
    void the_promise_holds(int arrangement, World.Contract contract) {
        List<String> broken = new ArrayList<>();
        boolean someRunMarkedAfterErasure = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            Played run = run(arrangement, contract, seed, ContentFirstSaga::withIdentityPlayedByHand);
            List<String> promises = brokenPromises(run);
            if (!promises.isEmpty()) {
                broken.add(replay(arrangement, contract, seed) + ": " + String.join("; ", promises));
            }
            someRunMarkedAfterErasure |= markedAfterErasure(run.world());
        }
        assertEquals(List.of(), broken, arrangement(arrangement) + ": the saga broke its promise in "
                + broken.size() + " of " + SEEDS + " runs");
        // without this a broker that politely delivered everything once, in order, would pass for
        // the adversary: a MARK after the ERASE cannot happen without a redelivery or a re-command
        assertTrue(someRunMarkedAfterErasure, "no run of " + SEEDS + " brought a part a MARK after its ERASE");
    }

    /**
     * A glue that gives the fact a new id on every delivery: a redelivered fact then opens a second
     * case once the first has completed, and the leaver ends with two.
     */
    @Test
    @DisplayName("the red case: a fresh fact id on every delivery breaks the promise")
    void a_broken_mapping_goes_red() {
        int[] deliveries = {0};
        Function<World, ContentFirstSaga> broken = world -> ContentFirstSaga.withIdentityPlayedByHand(world, fact -> {
            deliveries[0]++;
            return new Message.AccountDeletionRequested(
                    UUID.nameUUIDFromBytes(("delivery " + deliveries[0]).getBytes(StandardCharsets.UTF_8)).toString(),
                    fact.sagaId(), fact.email(), fact.userId(), fact.initiatedBy(), fact.policy());
        });
        List<String> red = List.of();
        for (long seed = 0; seed < SEEDS && red.isEmpty(); seed++) {
            red = brokenPromises(run(1, World.Contract.AT_LEAST_ONCE_PER_KEY, seed, broken));
        }
        assertFalse(red.isEmpty(), "a hundred seeds and the broken mapping never broke a promise");
        assertTrue(red.stream().anyMatch(promise -> promise.startsWith("the coordinator's cases for the leaver")),
                "red, but not for the reason the mapping gives: " + red);
    }

    @Test
    @DisplayName("the seed is the one portal-specs uses, and nothing in it is broken before the closure")
    void the_seed_starts_clean() {
        World world = new World(arrangement(1), World.Contract.AT_LEAST_ONCE_PER_KEY).seededAsTheCheckpoint();
        assertEquals(2, world.memes().rows().activeOf(world.alice()).size());
        assertEquals(2, world.comments().rows().activeOf(world.alice()).size());
        assertEquals(1, world.collections().rows().activeOf(world.alice()).size());
        assertFalse(world.collections().rows().list(world.bob(), CollectionsPart.LIST).isEmpty());
    }

    record Played(World world, ContentFirstSaga design) {
    }

    static Played run(int arrangement, World.Contract contract, long seed, Function<World, ContentFirstSaga> wiring) {
        World world = new World(arrangement(arrangement), contract).seededAsTheCheckpoint();
        ContentFirstSaga design = wiring.apply(world);
        design.identityClosesTheAccountOf(World.ALICE, world.alice());
        world.wire().broker().deliverAll(seed);
        return new Played(world, design);
    }

    /** Every promise this run broke, in words; empty when it kept them all. */
    static List<String> brokenPromises(Played run) {
        World world = run.world();
        UserId leaver = world.alice();
        UserId bystander = world.bob();
        List<String> broken = new ArrayList<>();

        // the leaver's content is gone: held neither visibly nor hidden, in any part
        if (!world.memes().rows().activeOf(leaver).isEmpty() || !world.memes().rows().pendingOf(leaver).isEmpty()) {
            broken.add("memes still holds " + world.memes().rows().activeOf(leaver).size() + " visible and "
                    + world.memes().rows().pendingOf(leaver).size() + " hidden memes of the leaver's");
        }
        for (String meme : List.of(Checkpoint.LEAVERS_MEME, Checkpoint.LEAVERS_OTHER_MEME)) {
            if (world.memes().rows().find(meme).isPresent() || world.memes().rows().isMarked(meme)) {
                broken.add("memes still holds " + meme);
            }
        }
        if (!world.comments().rows().activeOf(leaver).isEmpty() || !world.comments().rows().pendingOf(leaver).isEmpty()) {
            broken.add("comments still holds " + world.comments().rows().activeOf(leaver).size() + " visible and "
                    + world.comments().rows().pendingOf(leaver).size() + " hidden comments of the leaver's");
        }
        for (String comment : List.of(Checkpoint.LEAVERS_COMMENT_UNDER_THEIR_MEME, Checkpoint.LEAVERS_COMMENT_UNDER_BYSTANDERS)) {
            if (world.comments().rows().find(comment).isPresent() || world.comments().rows().isMarked(comment)) {
                broken.add("comments still holds " + comment);
            }
        }
        if (!world.collections().rows().activeOf(leaver).isEmpty() || !world.collections().rows().pendingOf(leaver).isEmpty()) {
            broken.add("collections still holds " + world.collections().rows().activeOf(leaver).size() + " visible and "
                    + world.collections().rows().pendingOf(leaver).size() + " hidden references of the leaver's");
        }

        // the bystander's own content: held, visible and still theirs
        if (!world.memes().rows().find(Checkpoint.BYSTANDERS_MEME)
                .map(meme -> meme.authorId().equals(Optional.of(bystander))).orElse(false)) {
            broken.add("the gallery no longer shows the bystander's meme as theirs");
        }
        if (!world.comments().rows().find(Checkpoint.BYSTANDERS_COMMENT)
                .map(comment -> comment.authorId().equals(Optional.of(bystander))).orElse(false)) {
            broken.add("the thread no longer shows the bystander's comment as theirs");
        }
        List<ItemRef> list = world.collections().rows().list(bystander, CollectionsPart.LIST);
        if (!list.containsAll(List.of(World.meme(Checkpoint.BYSTANDERS_MEME), World.comment(Checkpoint.BYSTANDERS_COMMENT)))
                || !world.collections().rows().pendingOf(bystander).isEmpty()) {
            broken.add("the bystander's list lost something of theirs: " + list);
        }
        // and nothing in it points at what the leaver had: the cascade the closure set off
        if (list.contains(World.meme(Checkpoint.LEAVERS_MEME))
                || list.contains(World.comment(Checkpoint.LEAVERS_COMMENT_UNDER_BYSTANDERS))) {
            broken.add("the bystander's list still points at the leaver's content: " + list);
        }

        // the coordinator closed the case, one case, for this fact however often it came
        List<String> cases = run.design().sagas().all().stream()
                .filter(saga -> leaver.value().equals(saga.userId))
                .map(saga -> saga.state)
                .toList();
        if (!cases.equals(List.of("COMPLETED"))) {
            broken.add("the coordinator's cases for the leaver are " + cases + ", not one COMPLETED");
        }

        // identity heard that the portal is clean, and never that it gave up
        List<String> verdicts = run.design().verdicts();
        if (!verdicts.contains(ClosureMessages.PORTAL_CONTENT_PURGED) || verdicts.contains(ClosureMessages.PORTAL_PURGE_FAILED)) {
            broken.add("identity was told " + verdicts);
        }

        if (!world.wire().broker().deadLetters().isEmpty()) {
            broken.add("given up on: " + world.wire().broker().deadLetters().stream().map(AnyBroker.Message::payload).toList());
        }
        if (!world.wire().failures().isEmpty()) {
            broken.add("consumers threw: " + world.wire().failures());
        }
        return broken;
    }

    /** Whether some part was told to mark the leaver's content after it had been told to erase it. */
    static boolean markedAfterErasure(World world) {
        return ContentFirstSaga.PARTICIPANTS.stream().anyMatch(part -> {
            List<String> heard = world.wire().deliveredTo(part, Wire.CONTENT_COMMANDS).stream()
                    .filter(Message.Command.class::isInstance)
                    .map(message -> ((Message.Command) message).type())
                    .toList();
            int erased = heard.indexOf(ClosureMessages.ERASE_USER_CONTENT);
            return erased >= 0 && heard.subList(erased + 1, heard.size()).contains(ClosureMessages.PURGE_USER_CONTENT);
        });
    }

    static Architecture arrangement(int number) {
        return Architecture.everyArrangement(PARTS).skip(number - 1L).findFirst().orElseThrow();
    }

    private static String replay(int arrangement, World.Contract contract, long seed) {
        return "run(" + arrangement + " " + arrangement(arrangement) + ", " + contract.name() + ", " + seed + ")";
    }
}
