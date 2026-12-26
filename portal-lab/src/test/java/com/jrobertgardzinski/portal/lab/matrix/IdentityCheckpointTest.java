package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.ContentFirstSaga;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 3's checkpoint: identity's glue, which stage 2 played by hand. On portal-specs' seed, with
 * the closure begun by the product's own scenario and the verdict settled by identity's, B keeps
 * every promise of stage 2's checkpoint and identity's own: the account goes, the deletion is
 * completed, one goodbye. And the three rules the lab rewrote from security's infrastructure, each
 * with a test (plan §6, stage 3).
 */
class IdentityCheckpointTest {

    static final String[] PARTS = {Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS, Parts.OFFBOARDING};
    static final int SEEDS = 100;

    static Stream<Arguments> everyArrangementUnderEveryContract() {
        int arrangements = (int) Architecture.everyArrangement(PARTS).count();
        return IntStream.rangeClosed(1, arrangements).boxed().flatMap(arrangement ->
                Stream.of(World.Contract.values()).map(contract -> Arguments.of(arrangement, contract)));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyArrangementUnderEveryContract")
    @DisplayName("with identity in play, the leaver's content and account go, once, and nobody else's does")
    void the_promise_holds_with_identity_in_play(int arrangement, World.Contract contract) {
        List<String> broken = new ArrayList<>();
        for (long seed = 0; seed < SEEDS; seed++) {
            CheckpointTest.Played run = closed(arrangement(arrangement), contract);
            run.world().wire().broker().deliverAll(seed);
            List<String> promises = new ArrayList<>(CheckpointTest.brokenPromises(run));
            promises.addAll(identitysPromises(run));
            if (!promises.isEmpty()) {
                broken.add("seed " + seed + ": " + String.join("; ", promises));
            }
        }
        assertEquals(List.of(), broken, arrangement(arrangement) + ": broken in " + broken.size() + " of " + SEEDS + " runs");
    }

    @Test
    @DisplayName("rule 1: every announcement carries a fact id of its own, so a second closure is not taken for a replay")
    void every_announcement_has_a_new_fact_id() {
        CheckpointTest.Played run = closed(Architecture.monolith(), World.Contract.AT_LEAST_ONCE_PER_KEY);
        World world = run.world();
        // the portal gave up on the first closure (by hand: offboarding's clock is stage 5's), and
        // alice's account was given back; then the deletion begins again
        world.identity().runner().run(world.identity().compensatePurge(),
                new CompensatePurge.Input(Optional.empty(), () -> World.ALICE));
        world.identity().beginAccountDeletion(true).execute(AccountClosure.requestedByOwner(World.ALICE));

        List<Message.AccountDeletionRequested> facts = world.wire().posted().stream()
                .map(Wire.Post::message)
                .filter(Message.AccountDeletionRequested.class::isInstance)
                .map(Message.AccountDeletionRequested.class::cast)
                .toList();
        assertEquals(2, facts.size(), facts.toString());
        assertNotEquals(facts.get(0).id(), facts.get(1).id());

        // the second fact is not taken for a replay of the first: it joins the running case and
        // hands it the deletion now waiting, so the verdict settles that one and the account goes
        world.wire().broker().deliverAll(0);
        assertEquals(List.of(facts.get(1).sagaId()), run.design().sagas().all().stream()
                .filter(saga -> world.alice().value().equals(saga.userId))
                .map(saga -> String.valueOf(saga.securitySagaId))
                .toList());
        assertTrue(world.identity().accounts().findBy(World.ALICE).isEmpty());
    }

    @Test
    @DisplayName("rule 2: a verdict is acted on once per message id; its second delivery is a duplicate")
    void a_verdict_is_acted_on_once_per_id() {
        CheckpointTest.Played run = closed(Architecture.monolith(), World.Contract.AT_LEAST_ONCE_PER_KEY);
        run.world().wire().broker().deliverAll(0);
        Message.Verdict verdict = thePurgedVerdict(run.world());

        run.world().wire().topics().enqueue(new Wire.Post(Wire.OFFBOARDING_EVENTS, "again", verdict));
        run.world().wire().broker().deliverAll(1);

        assertInstanceOf(OrchestrationRunner.Delivery.Duplicate.class, run.design().identityAnswered().getLast());
        assertTrue(run.design().settledVerdicts().contains(verdict.id()));
        assertEquals(1, goodbyes(run.world()));
    }

    @Test
    @DisplayName("rule 3: a verdict without an id is acted on every time it arrives")
    void a_verdict_without_an_id_runs_every_time() {
        CheckpointTest.Played run = closed(Architecture.monolith(), World.Contract.AT_LEAST_ONCE_PER_KEY);
        run.world().wire().broker().deliverAll(0);
        Message.Verdict verdict = thePurgedVerdict(run.world());
        Message.Verdict anonymous = new Message.Verdict(null, verdict.type(), verdict.email(), verdict.sagaId(),
                verdict.confirmed());
        int answeredBefore = run.design().identityAnswered().size();

        run.world().wire().topics().enqueue(new Wire.Post(Wire.OFFBOARDING_EVENTS, "again", anonymous));
        run.world().wire().topics().enqueue(new Wire.Post(Wire.OFFBOARDING_EVENTS, "again", anonymous));
        run.world().wire().broker().deliverAll(1);

        List<Object> answers = run.design().identityAnswered();
        assertTrue(answers.size() >= answeredBefore + 2, answers.toString());
        answers.subList(answeredBefore, answers.size())
                .forEach(answer -> assertInstanceOf(CompletePurge.Result.NoRunningDeletion.class, answer));
    }

    /** The closure begun by the product's scenario, with B in play; nothing delivered yet. */
    private static CheckpointTest.Played closed(Architecture architecture, World.Contract contract) {
        World world = new World(architecture, contract).seededAsTheCheckpoint();
        ContentFirstSaga design = ContentFirstSaga.withIdentityInPlay(world);
        world.aliceClosesHerAccount(ignored -> design.purge());
        return new CheckpointTest.Played(world, design);
    }

    private static List<String> identitysPromises(CheckpointTest.Played run) {
        World world = run.world();
        List<String> broken = new ArrayList<>();
        if (world.identity().accounts().findBy(World.ALICE).isPresent()) {
            broken.add("the leaver's account is still there");
        }
        if (world.identity().deletions().isRunning(World.ALICE.value())
                || world.identity().deletions().lastSagaWasCompensated(World.ALICE.value())) {
            broken.add("identity's deletion did not complete");
        }
        if (goodbyes(world) != 1) {
            broken.add("the leaver was said goodbye " + goodbyes(world) + " times");
        }
        List<Object> answers = run.design().identityAnswered();
        if (answers.isEmpty() || !(answers.getFirst() instanceof OrchestrationRunner.Delivery.Handled<?>(var first)
                && first instanceof CompletePurge.Result.Completed)
                || !answers.subList(1, answers.size()).stream().allMatch(OrchestrationRunner.Delivery.Duplicate.class::isInstance)) {
            broken.add("identity answered " + answers);
        }
        return broken;
    }

    private static Message.Verdict thePurgedVerdict(World world) {
        return world.wire().posted().stream()
                .map(Wire.Post::message)
                .filter(Message.Verdict.class::isInstance)
                .map(Message.Verdict.class::cast)
                .filter(verdict -> ClosureMessages.PORTAL_CONTENT_PURGED.equals(verdict.type()))
                .findFirst().orElseThrow();
    }

    private static long goodbyes(World world) {
        return world.wire().posted().stream().filter(post -> post.message() instanceof Message.Goodbye).count();
    }

    static Architecture arrangement(int number) {
        return Architecture.everyArrangement(PARTS).skip(number - 1L).findFirst().orElseThrow();
    }
}
