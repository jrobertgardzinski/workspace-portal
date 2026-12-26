package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.collections.deletion.CollectionsDeletionParticipant;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Delivery;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Message;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Order;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.orchestration.test.Architecture.DistributedTransaction;
import com.jrobertgardzinski.portal.world.ContentIds;
import com.jrobertgardzinski.portal.world.Identities;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.COLLECTIONS;
import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.COMMENTS;
import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.CONTENT_COMMANDS;
import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.FAVOURITES;
import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.MEMES;
import static com.jrobertgardzinski.portal.closure.ClosureArchitecture.PARTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The account-closure saga's promise, asked of every way its four parts can be deployed and of a
 * broker that keeps no more than it must: at least once, in order per key or in no order at all.
 *
 * <p>The question it answers is the one to settle BEFORE the application layer is written: does
 * the saga as it stands depend on being a monolith, or on being services, or on a broker better
 * than the weakest one anybody would choose? So it runs the real router and the real three
 * participants ({@link ClosureArchitecture}) under every grouping of {@code offboarding}, {@code memes},
 * {@code comments} and {@code collections} into services — the monolith, one service each, and the
 * thirteen in between — and lets a seeded adversary deliver, duplicate and reorder everything the
 * contract allows, a hundred seeds per arrangement and contract.
 *
 * <p>The promise, read off the fakes directly:
 * <ul>
 *   <li>the leaver's content is GONE from every part — not in the store, which says more than "the
 *       repository cannot see it": a hidden row is invisible too;</li>
 *   <li>the bystander's own content is untouched, and nothing in their list points at the
 *       leaver's content any more (the cascade the closure sets off, on the same broker);</li>
 *   <li>the coordinator holds one case for the leaver, and it is complete;</li>
 *   <li>identity heard {@code PORTAL_CONTENT_PURGED} at least once and {@code PORTAL_PURGE_FAILED}
 *       never;</li>
 *   <li>no message was given up on, and no consumer threw — above all no
 *       {@link DistributedTransaction}, which is the architecture refusing work one transaction would
 *       have had to take back in two databases.</li>
 * </ul>
 *
 * <p>A broken promise names its arrangement, its contract and its seed: {@link #run} with those
 * three replays exactly that run.
 *
 * <p>{@link #one_transaction_over_every_part()} is the control. A green matrix proves nothing about
 * a simulation that could not have gone red, so the same architectures are shown refusing what they
 * should refuse.
 */
class ClosureUnderEveryArrangementTest {

    private static final int SEEDS = 100;

    private static final String LEAVER_EMAIL = "leaver@example.com";
    private static final UserId LEAVER = Identities.idOf(LEAVER_EMAIL);
    private static final UserId BYSTANDER = Identities.idOf("bystander@example.com");

    private static final String LEAVERS_MEME = ContentIds.of("the leaver's meme");
    private static final String LEAVERS_OTHER_MEME = ContentIds.of("the leaver's other meme");
    private static final String BYSTANDERS_MEME = ContentIds.of("the bystander's meme");
    private static final String LEAVERS_COMMENT_UNDER_THEIR_MEME = ContentIds.of("the leaver's comment under their meme");
    private static final String LEAVERS_COMMENT_UNDER_BYSTANDERS = ContentIds.of("the leaver's comment under the bystander's meme");
    private static final String BYSTANDERS_COMMENT = ContentIds.of("the bystander's comment");

    /** The ids above by their names, so a broken promise says which row in words. */
    private static final Map<String, String> NAMES = names();

    /** The contracts the saga is asked to survive: the weakest a broker could keep and still be one. */
    enum Contract {
        AT_LEAST_ONCE_PER_KEY(Delivery.AT_LEAST_ONCE, Order.PER_KEY),
        AT_LEAST_ONCE_NO_ORDER(Delivery.AT_LEAST_ONCE, Order.NONE);

        final Delivery delivery;
        final Order order;

        Contract(Delivery delivery, Order order) {
            this.delivery = delivery;
            this.order = order;
        }
    }

    static Stream<Arguments> everyArrangementUnderEveryContract() {
        return Architecture.everyArrangement(PARTS).map(Architecture::toString).flatMap(arrangement ->
                Stream.of(Contract.values()).map(contract -> Arguments.of(arrangement, contract)));
    }

    @ParameterizedTest(name = "{0} — {1}")
    @MethodSource("everyArrangementUnderEveryContract")
    @DisplayName("the leaver's content goes from every part, nobody else's does, and identity hears the portal is clean")
    void the_promise_holds(String arrangement, Contract contract) {
        List<String> broken = new ArrayList<>();
        boolean someRunMarkedAfterErasure = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            ClosureArchitecture world;
            try {
                world = run(arrangement, contract, seed);
            } catch (RuntimeException aborted) {
                // the broker gives up on nothing by throwing, so this is the run itself breaking:
                // an event loop, or something thrown past the consumers
                broken.add(replay(arrangement, contract, seed) + ": the run threw " + aborted);
                continue;
            }
            List<String> promises = brokenPromises(world);
            if (!promises.isEmpty()) {
                broken.add(replay(arrangement, contract, seed) + ": " + String.join("; ", promises));
            }
            someRunMarkedAfterErasure |= markedAfterErasure(world);
        }
        assertEquals(List.of(), broken, "the saga broke its promise in " + broken.size() + " of " + SEEDS + " runs");
        // without this a broker that politely delivered everything once, in order, would pass for
        // the adversary and the matrix would be a hundred copies of the happy path. A MARK after
        // the ERASE is the delivery that would bring back, or re-confirm, what a part has already
        // destroyed, and it cannot happen without a redelivery or a re-command
        assertTrue(someRunMarkedAfterErasure, "no run of " + SEEDS + " brought a part a MARK after its ERASE:"
                + " the adversary never tried the one interleaving the participants' idempotence is for");
    }

    /**
     * Every part's share of the erasure in ONE transaction, opened in memes' database — the code a
     * monolith would let anybody write, and what the saga's three transactions exist to avoid.
     */
    static final class ErasedInOneTransaction extends AllOrNothing<UserId, Void> {

        private final ClosureArchitecture world;

        ErasedInOneTransaction(ClosureArchitecture world) {
            this.world = world;
        }

        @Override
        protected Void execute(UserId leaver) {
            world.eraseMemesOf(leaver);
            world.eraseCommentsOf(leaver);
            world.eraseCollectionsOf(leaver);
            return null;
        }
    }

    @Test
    @DisplayName("the control: one transaction over the three parts holds only where they are one service, and elsewhere is refused and leaves everything")
    void one_transaction_over_every_part() {
        List<String> every = new ArrayList<>();
        List<String> holds = new ArrayList<>();
        Architecture.everyArrangement(PARTS).forEach(architecture -> {
            every.add(architecture.toString());
            ClosureArchitecture world = new ClosureArchitecture(architecture, Delivery.AT_LEAST_ONCE, Order.PER_KEY);
            seed(world);
            try {
                architecture.runner(MEMES).run(new ErasedInOneTransaction(world), LEAVER);
                holds.add(architecture.toString());
                assertTrue(world.memes.activeOf(LEAVER).isEmpty() && world.comments.activeOf(LEAVER).isEmpty()
                        && world.collections.activeOf(LEAVER).isEmpty(), architecture + ": it committed and left the leaver's content");
            } catch (DistributedTransaction refused) {
                // refused, and the part that wrote first took its writes back: nothing is half-done
                assertEquals(2, world.memes.activeOf(LEAVER).size(), architecture + ": " + refused.getMessage());
                assertEquals(2, world.comments.activeOf(LEAVER).size(), architecture + ": " + refused.getMessage());
                assertEquals(1, world.collections.activeOf(LEAVER).size(), architecture + ": " + refused.getMessage());
                assertTrue(world.memes.pendingOf(LEAVER).isEmpty() && world.comments.pendingOf(LEAVER).isEmpty()
                        && world.collections.pendingOf(LEAVER).isEmpty(), architecture + ": a refused transaction left a mark");
            }
        });

        assertEquals(15, every.size(), "four parts group into services fifteen ways");
        assertEquals(Set.of("{offboarding} {memes, comments, collections}", "{offboarding, memes, comments, collections}"),
                Set.copyOf(holds), "the arrangements in which memes, comments and collections are one service");
    }

    /**
     * One run, from the seeded portal to a broker with nothing left to deliver. A broken promise
     * of {@link #the_promise_holds} prints the three arguments that repeat it.
     */
    static ClosureArchitecture run(String arrangement, Contract contract, long seed) {
        ClosureArchitecture world = new ClosureArchitecture(arrangement(arrangement), contract.delivery, contract.order);
        seed(world);
        world.identityClosesTheAccountOf(LEAVER_EMAIL, LEAVER);
        world.broker().deliverAll(seed);
        return world;
    }

    /**
     * The leaver has content in every part; the bystander has their own, and two pointers at the
     * leaver's in their list. Two of the leaver's comments, one under their own meme — which the
     * closure erases and the cascade of that meme drops, in whichever order the broker likes — and
     * one under the bystander's, which only the closure can reach.
     */
    private static void seed(ClosureArchitecture world) {
        world.memes.posted(LEAVERS_MEME, LEAVER);
        world.memes.posted(LEAVERS_OTHER_MEME, LEAVER);
        world.memes.posted(BYSTANDERS_MEME, BYSTANDER);

        world.comments.wrote(LEAVERS_COMMENT_UNDER_THEIR_MEME, LEAVERS_MEME, LEAVER);
        world.comments.wrote(LEAVERS_COMMENT_UNDER_BYSTANDERS, BYSTANDERS_MEME, LEAVER);
        world.comments.wrote(BYSTANDERS_COMMENT, BYSTANDERS_MEME, BYSTANDER);

        world.collections.add(LEAVER, FAVOURITES, meme(BYSTANDERS_MEME));
        world.collections.add(BYSTANDER, FAVOURITES, meme(BYSTANDERS_MEME));
        world.collections.add(BYSTANDER, FAVOURITES, comment(BYSTANDERS_COMMENT));
        world.collections.add(BYSTANDER, FAVOURITES, meme(LEAVERS_MEME));
        world.collections.add(BYSTANDER, FAVOURITES, comment(LEAVERS_COMMENT_UNDER_BYSTANDERS));
    }

    /** Every promise this run broke, in words; empty when it kept them all. */
    private static List<String> brokenPromises(ClosureArchitecture world) {
        List<String> broken = new ArrayList<>();

        // the leaver's content is gone: held neither visibly nor hidden, in any part
        if (!world.memes.activeOf(LEAVER).isEmpty() || !world.memes.pendingOf(LEAVER).isEmpty()) {
            broken.add("memes still holds " + world.memes.activeOf(LEAVER).size() + " visible and "
                    + world.memes.pendingOf(LEAVER).size() + " hidden memes of the leaver's");
        }
        for (String meme : List.of(LEAVERS_MEME, LEAVERS_OTHER_MEME)) {
            if (world.memes.find(meme).isPresent() || world.memes.isMarked(meme)) {
                broken.add("memes still holds " + NAMES.get(meme));
            }
        }
        if (!world.comments.activeOf(LEAVER).isEmpty() || !world.comments.pendingOf(LEAVER).isEmpty()) {
            broken.add("comments still holds " + world.comments.activeOf(LEAVER).size() + " visible and "
                    + world.comments.pendingOf(LEAVER).size() + " hidden comments of the leaver's");
        }
        for (String comment : List.of(LEAVERS_COMMENT_UNDER_THEIR_MEME, LEAVERS_COMMENT_UNDER_BYSTANDERS)) {
            if (world.comments.find(comment).isPresent() || world.comments.isMarked(comment)) {
                broken.add("comments still holds " + NAMES.get(comment));
            }
        }
        if (!world.collections.activeOf(LEAVER).isEmpty() || !world.collections.pendingOf(LEAVER).isEmpty()) {
            broken.add("collections still holds " + world.collections.activeOf(LEAVER).size() + " visible and "
                    + world.collections.pendingOf(LEAVER).size() + " hidden references of the leaver's");
        }

        // the bystander's own content: held, visible and still theirs
        if (!world.memes.find(BYSTANDERS_MEME).map(meme -> meme.authorId().equals(Optional.of(BYSTANDER))).orElse(false)) {
            broken.add("the gallery no longer shows " + NAMES.get(BYSTANDERS_MEME) + " as theirs");
        }
        if (!world.comments.find(BYSTANDERS_COMMENT).map(comment -> comment.authorId().equals(Optional.of(BYSTANDER))).orElse(false)) {
            broken.add("the thread no longer shows " + NAMES.get(BYSTANDERS_COMMENT) + " as theirs");
        }
        List<ItemRef> list = world.collections.list(BYSTANDER, FAVOURITES);
        if (!list.containsAll(List.of(meme(BYSTANDERS_MEME), comment(BYSTANDERS_COMMENT)))
                || !world.collections.pendingOf(BYSTANDER).isEmpty()) {
            broken.add("the bystander's list lost something of theirs: " + list);
        }
        // and nothing in it points at what the leaver had: the cascade the closure set off
        if (list.contains(meme(LEAVERS_MEME)) || list.contains(comment(LEAVERS_COMMENT_UNDER_BYSTANDERS))) {
            broken.add("the bystander's list still points at the leaver's content: " + list);
        }

        // the coordinator closed the case, one case, for this fact however often it came
        List<String> cases = world.sagas.all().stream()
                .filter(saga -> LEAVER.value().equals(saga.userId))
                .map(saga -> saga.state)
                .toList();
        if (!cases.equals(List.of("COMPLETED"))) {
            broken.add("the coordinator's cases for the leaver are " + cases + ", not one COMPLETED");
        }

        // identity heard that the portal is clean, and never that it gave up
        List<String> verdicts = world.verdicts();
        if (!verdicts.contains(ClosureMessages.PORTAL_CONTENT_PURGED) || verdicts.contains(ClosureMessages.PORTAL_PURGE_FAILED)) {
            broken.add("identity was told " + verdicts);
        }

        if (!world.broker().deadLetters().isEmpty()) {
            broken.add("given up on: " + world.broker().deadLetters().stream().map(Message::payload).toList());
        }
        if (!world.failures().isEmpty()) {
            broken.add("consumers threw: " + world.failures());
        }
        return broken;
    }

    /** Whether some part was told to mark the leaver's content after it had been told to erase it. */
    private static boolean markedAfterErasure(ClosureArchitecture world) {
        return Stream.of(MEMES, COMMENTS, COLLECTIONS).anyMatch(part -> {
            List<String> heard = world.typesDeliveredTo(part, CONTENT_COMMANDS);
            int erased = heard.indexOf(ClosureMessages.ERASE_USER_CONTENT);
            return erased >= 0 && heard.subList(erased + 1, heard.size()).contains(ClosureMessages.PURGE_USER_CONTENT);
        });
    }

    private static Architecture arrangement(String name) {
        return Architecture.everyArrangement(PARTS)
                .filter(architecture -> architecture.toString().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no arrangement of " + List.of(PARTS) + " is " + name));
    }

    private static String replay(String arrangement, Contract contract, long seed) {
        return "run(\"" + arrangement + "\", " + contract + ", " + seed + ")";
    }

    private static ItemRef meme(String id) {
        return new ItemRef(CollectionsDeletionParticipant.MEME_ITEM_TYPE, id);
    }

    private static ItemRef comment(String id) {
        return new ItemRef(CollectionsDeletionParticipant.COMMENT_ITEM_TYPE, id);
    }

    private static Map<String, String> names() {
        Map<String, String> names = new LinkedHashMap<>();
        for (String name : List.of("the leaver's meme", "the leaver's other meme", "the bystander's meme",
                "the leaver's comment under their meme", "the leaver's comment under the bystander's meme",
                "the bystander's comment")) {
            names.put(ContentIds.of(name), name);
        }
        return Map.copyOf(names);
    }
}
