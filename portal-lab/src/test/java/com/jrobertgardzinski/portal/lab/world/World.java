package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.collections.deletion.CollectionsDeletionParticipant;
import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.comments.deletion.CommentsDeletionParticipant;
import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Delivery;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Order;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * The portal as far as closing an account reaches, built on one {@link Architecture}: the parts, each on
 * the database its arrangement gives it, one {@link Wire} between them, and a clock that moves only
 * when a tick is delivered: then what was held and whose hour has come goes out, and every job that
 * runs on a schedule runs — identity's {@code CompensateOverduePurges} always, a design's own sweeper
 * if it has one ({@link #everyTick}). A run without ticks is a run in which no time passes.
 * A meme's cascade is wired here, because it belongs to every design: memes announces a meme gone,
 * comments drops its thread and says which comments went, collections drops the pointers at both.
 *
 * <p>Two seeds. {@link #seeded()} is the background of {@code specs-2/closing-an-account.feature}
 * — alice has 2 memes, 3 comments and 4 saved references, and bob saved one of her memes — plus what
 * a law needs to have something to watch: alice's ballots, her session, second factor, recovery
 * codes, a mailed link and a step-up she has just earned. {@link #seededAsTheCheckpoint()} is the
 * seed of portal-specs' {@code ClosureUnderEveryArrangementTest}, which design B is compared with.
 */
public final class World {

    /** What the broker between the parts promises; the two portal-specs' closure matrix uses. */
    public enum Contract {
        AT_LEAST_ONCE_PER_KEY(Delivery.AT_LEAST_ONCE, Order.PER_KEY),
        AT_LEAST_ONCE_NO_ORDER(Delivery.AT_LEAST_ONCE, Order.NONE);

        private final Delivery delivery;
        private final Order order;

        Contract(Delivery delivery, Order order) {
            this.delivery = delivery;
            this.order = order;
        }

        Delivery delivery() {
            return delivery;
        }

        Order order() {
            return order;
        }

        @Override
        public String toString() {
            return delivery + "/" + order;
        }
    }

    public static final Email ALICE = Email.of("alice@example.com");
    public static final Email BOB = Email.of("bob@example.com");

    public static final int ALICES_MEMES = 2;
    public static final int ALICES_COMMENTS = 3;
    public static final int ALICES_REFERENCES = 4;

    static final String BOBS_MEME = idOf("bob's meme");
    static final String BOBS_COMMENT = idOf("bob's comment");

    /** The rows of the checkpoint's seed; alice is the leaver, bob the bystander. */
    public static final class Checkpoint {
        public static final String LEAVERS_MEME = idOf("the leaver's meme");
        public static final String LEAVERS_OTHER_MEME = idOf("the leaver's other meme");
        public static final String BYSTANDERS_MEME = idOf("the bystander's meme");
        public static final String LEAVERS_COMMENT_UNDER_THEIR_MEME = idOf("the leaver's comment under their meme");
        public static final String LEAVERS_COMMENT_UNDER_BYSTANDERS = idOf("the leaver's comment under the bystander's meme");
        public static final String BYSTANDERS_COMMENT = idOf("the bystander's comment");

        private Checkpoint() {
        }
    }

    /** When every run begins. */
    public static final Instant START = Instant.parse("2026-12-12T12:00:00Z");
    /**
     * How far one tick moves the clock: security's give-up job runs every 30 s
     * ({@code AccountDeletionTimeouts}), offboarding's sweeper every 15 s ({@code Main.SWEEP_EVERY}).
     * A coarser tick would stretch the sweeper's rounds: a case is overdue only strictly after
     * 120 s, so with a minute's tick each round takes three.
     */
    public static final Duration TICK = Duration.ofSeconds(30);
    /** The group that keeps the time. */
    public static final String TIME = "time";

    private static final List<String> EVERY_PART =
            List.of(Parts.IDENTITY, Parts.OFFBOARDING, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS);

    private final Architecture architecture;
    private final AdjustableClock clock = new AdjustableClock(START, ZoneOffset.UTC);
    private final List<Runnable> onSchedule = new ArrayList<>();
    private final Wire wire;
    private final IdentityPart identity;
    private final MemesPart memes;
    private final CommentsPart comments;
    private final CollectionsPart collections;
    private UserId alice;
    private UserId bob;
    private AccessToken alicesStepUp;

    public World(Architecture architecture, Contract contract) {
        this.architecture = architecture;
        this.wire = new Wire(contract, clock);
        this.identity = new IdentityPart(architecture.database(Parts.IDENTITY), architecture.runner(Parts.IDENTITY), clock,
                wire.topics());
        this.memes = new MemesPart(architecture.database(Parts.MEMES), clock, wire.topics());
        this.comments = new CommentsPart(architecture.database(Parts.COMMENTS), clock, wire.topics());
        this.collections = new CollectionsPart(architecture.database(Parts.COLLECTIONS), clock);

        // time: a tick moves the clock, lets out what was waiting for it, and runs the schedule —
        // identity gives up on a deletion the portal has not answered in time, whatever the design
        onSchedule.add(() -> identity.runner().run(identity.compensateOverduePurges(), null));
        wire.consume(TIME, Wire.CLOCK, post -> {
            clock.advance(TICK);
            wire.releaseDue();
            onSchedule.forEach(Runnable::run);
        });

        CommentsDeletionParticipant threads = comments.deletionParticipant();
        CollectionsDeletionParticipant pointers = collections.deletionParticipant();
        wire.consume(Parts.COMMENTS, Wire.MEMES_EVENTS, post -> {
            if (post.message() instanceof Message.MemeDeleted deleted) {
                MemeDeleted.of(deleted.memeId()).ifPresent(threads::handle);
            }
        });
        wire.consume(Parts.COLLECTIONS, Wire.MEMES_EVENTS, post -> {
            if (post.message() instanceof Message.MemeDeleted deleted) {
                MemeDeleted.of(deleted.memeId()).ifPresent(pointers::handle);
            }
        });
        wire.consume(Parts.COLLECTIONS, Wire.COMMENTS_EVENTS, post -> {
            if (post.message() instanceof Message.CommentsDeleted deleted) {
                CommentsDeleted.of(deleted.memeId(), deleted.commentIds()).ifPresent(pointers::handle);
            }
        });
    }

    /** A job a design runs on a schedule, such as its coordinator's sweeper: run on every tick, after identity's. */
    public void everyTick(Runnable job) {
        onSchedule.add(job);
    }

    /** The background of specs-2, written outside any transaction. */
    public World seeded() {
        registerAliceAndBob();

        memes.posted(BOBS_MEME, bob);
        for (int i = 1; i <= ALICES_MEMES; i++) {
            memes.posted(memeOfAlice(i), alice);
        }
        comments.wrote(BOBS_COMMENT, BOBS_MEME, bob);
        for (int i = 1; i <= ALICES_COMMENTS; i++) {
            comments.wrote(idOf("alice's comment " + i), BOBS_MEME, alice);
        }
        for (int i = 1; i <= ALICES_REFERENCES; i++) {
            collections.saved(alice, meme(idOf("somebody's meme " + i)));
        }
        collections.saved(bob, meme(memeOfAlice(1)));

        memes.upvoted(BOBS_MEME, alice);
        comments.upvoted(BOBS_COMMENT, alice);
        return this;
    }

    /**
     * The seed of portal-specs' closure matrix. The leaver has content in every part; the bystander
     * has their own, and two pointers at the leaver's in their list. Two of the leaver's comments,
     * one under their own meme — which the closure erases and the cascade of that meme drops, in
     * whichever order the broker likes — and one under the bystander's, which only the closure can
     * reach.
     */
    public World seededAsTheCheckpoint() {
        registerAliceAndBob();

        memes.posted(Checkpoint.LEAVERS_MEME, alice);
        memes.posted(Checkpoint.LEAVERS_OTHER_MEME, alice);
        memes.posted(Checkpoint.BYSTANDERS_MEME, bob);

        comments.wrote(Checkpoint.LEAVERS_COMMENT_UNDER_THEIR_MEME, Checkpoint.LEAVERS_MEME, alice);
        comments.wrote(Checkpoint.LEAVERS_COMMENT_UNDER_BYSTANDERS, Checkpoint.BYSTANDERS_MEME, alice);
        comments.wrote(Checkpoint.BYSTANDERS_COMMENT, Checkpoint.BYSTANDERS_MEME, bob);

        collections.saved(alice, meme(Checkpoint.BYSTANDERS_MEME));
        collections.saved(bob, meme(Checkpoint.BYSTANDERS_MEME));
        collections.saved(bob, comment(Checkpoint.BYSTANDERS_COMMENT));
        collections.saved(bob, meme(Checkpoint.LEAVERS_MEME));
        collections.saved(bob, comment(Checkpoint.LEAVERS_COMMENT_UNDER_BYSTANDERS));
        return this;
    }

    private void registerAliceAndBob() {
        alice = identity.register(ALICE);
        bob = identity.register(BOB);
        alicesStepUp = identity.steppedUp(StepUpAction.DELETE_ACCOUNT);
    }

    /**
     * Alice asks to be forgotten, through the product's own scenario, with {@code design} as its
     * ContentPurge, on identity's runner. Whatever the scenario throws reaches the caller.
     */
    public StartAccountDeletion.Result aliceClosesHerAccount(Function<World, ContentPurge> design) {
        StartAccountDeletion scenario = identity.startAccountDeletion(design.apply(this));
        return identity.runner().run(scenario, new StartAccountDeletion.Input(
                () -> new Caller(ALICE),
                () -> alicesStepUp,
                () -> ALICE,
                PurgeChoices::serviceDefaults));
    }

    /** What the laws read: the committed state, never the inside of an open transaction. */
    public Snapshot snapshot() {
        for (String part : EVERY_PART) {
            if (architecture.database(part).isOpen()) {
                throw new IllegalStateException("a snapshot inside an open transaction would see uncommitted rows");
            }
        }
        String voter = alice.toString();
        return new Snapshot(
                identity.accounts().findBy(ALICE).isPresent(),
                identity.accounts().isPendingDeletion(ALICE),
                identity.sessions().listActiveSessions(ALICE).size(),
                identity.factors().findByUser(ALICE).size(),
                identity.factors().unusedRecoveryCodes(ALICE),
                identity.mailedLinks().hasPendingResetFor(ALICE),
                identity.holdsStepUp(alicesStepUp, StepUpAction.DELETE_ACCOUNT),
                memes.rows().activeOf(alice).size(),
                memes.rows().pendingOf(alice).size(),
                comments.rows().activeOf(alice).size(),
                comments.rows().pendingOf(alice).size(),
                collections.rows().activeOf(alice).size(),
                collections.rows().pendingOf(alice).size(),
                (memes.votes().voteOf(BOBS_MEME, voter).isPresent() ? 1 : 0)
                        + (comments.votes().voteOf(BOBS_COMMENT, voter).isPresent() ? 1 : 0),
                wire.posted().size());
    }

    public static ItemRef meme(String id) {
        return new ItemRef(CollectionsDeletionParticipant.MEME_ITEM_TYPE, id);
    }

    public static ItemRef comment(String id) {
        return new ItemRef(CollectionsDeletionParticipant.COMMENT_ITEM_TYPE, id);
    }

    private static String memeOfAlice(int which) {
        return idOf("alice's meme " + which);
    }

    /**
     * A content id: a UUID, as production's are, derived from a name so a seed replays the same
     * run. The cascade drops a fact whose id is not UUID-shaped ({@code Ids.usable} in
     * meme-deletion), so readable ids would quietly switch it off.
     */
    public static String idOf(String name) {
        return UUID.nameUUIDFromBytes(("content:" + name).getBytes(StandardCharsets.UTF_8)).toString();
    }

    public AdjustableClock clock() {
        return clock;
    }

    /** The meme alice tries to take down while a closure has it hidden. */
    public static String firstMemeOfAlice() {
        return memeOfAlice(1);
    }

    public Architecture architecture() {
        return architecture;
    }

    public Wire wire() {
        return wire;
    }

    public IdentityPart identity() {
        return identity;
    }

    public MemesPart memes() {
        return memes;
    }

    public CommentsPart comments() {
        return comments;
    }

    public CollectionsPart collections() {
        return collections;
    }

    /** Alice's id, which the content parts key her rows on; known once the world is seeded. */
    public UserId alice() {
        return alice;
    }

    /** Bob's id: the bystander. */
    public UserId bob() {
        return bob;
    }
}
