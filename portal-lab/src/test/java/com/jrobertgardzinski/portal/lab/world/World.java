package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.AnyBroker;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Delivery;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Order;
import com.jrobertgardzinski.orchestration.test.Estate;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Function;

/**
 * The portal as far as closing an account reaches, built on one {@link Estate}: four parts, each
 * on the database its arrangement gives it, one broker between them, a clock that does not move.
 *
 * <p>The seed is the background of {@code specs-2/closing-an-account.feature} — alice has 2 memes,
 * 3 comments and 4 saved references, and bob saved one of her memes — plus what a law needs to have
 * something to watch: alice's ballots, her session, second factor, recovery codes, a mailed link
 * and a step-up she has just earned.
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

    static final String BOBS_MEME = "bob-meme-1";
    static final String BOBS_COMMENT = "bob-comment-1";

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"), ZoneOffset.UTC);

    private final Estate estate;
    private final AnyBroker<Message> broker;
    private final IdentityPart identity;
    private final MemesPart memes;
    private final CommentsPart comments;
    private final CollectionsPart collections;
    private UserId alice;
    private AccessToken alicesStepUp;

    public World(Estate estate, Contract contract) {
        this.estate = estate;
        this.broker = AnyBroker.guaranteeing(contract.delivery, contract.order, World::keyOf);
        this.identity = new IdentityPart(estate.database(Parts.IDENTITY), estate.runner(Parts.IDENTITY), CLOCK, broker);
        this.memes = new MemesPart(estate.database(Parts.MEMES), CLOCK, broker);
        this.comments = new CommentsPart(estate.database(Parts.COMMENTS), CLOCK, broker);
        this.collections = new CollectionsPart(estate.database(Parts.COLLECTIONS), CLOCK);
    }

    /** The background of the promises, written outside any transaction. */
    public World seeded() {
        alice = identity.register(ALICE);
        UserId bob = identity.register(BOB);

        memes.posted(BOBS_MEME, bob);
        for (int i = 1; i <= ALICES_MEMES; i++) {
            memes.posted(memeOfAlice(i), alice);
        }
        comments.wrote(BOBS_COMMENT, BOBS_MEME, bob);
        for (int i = 1; i <= ALICES_COMMENTS; i++) {
            comments.wrote("alice-comment-" + i, BOBS_MEME, alice);
        }
        for (int i = 1; i <= ALICES_REFERENCES; i++) {
            collections.saved(alice, new ItemRef("meme", "elsewhere-meme-" + i));
        }
        collections.saved(bob, new ItemRef("meme", memeOfAlice(1)));

        memes.upvoted(BOBS_MEME, alice);
        comments.upvoted(BOBS_COMMENT, alice);

        alicesStepUp = identity.steppedUp(StepUpAction.DELETE_ACCOUNT);
        return this;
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
        if (estate.database(Parts.IDENTITY).isOpen() || estate.database(Parts.MEMES).isOpen()
                || estate.database(Parts.COMMENTS).isOpen() || estate.database(Parts.COLLECTIONS).isOpen()) {
            throw new IllegalStateException("a snapshot inside an open transaction would see uncommitted rows");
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
                broker.pending().size() + broker.delivered().size());
    }

    private static String memeOfAlice(int which) {
        return "alice-meme-" + which;
    }

    private static String keyOf(Message message) {
        return switch (message) {
            case Message.ClosureAnnounced announced -> announced.email();
            case Message.Goodbye goodbye -> goodbye.email();
            case Message.Apology apology -> apology.email();
            case Message.MemeDeleted deleted -> deleted.memeId();
            case Message.CommentsDeleted deleted -> deleted.memeId();
        };
    }

    public Estate estate() {
        return estate;
    }

    public AnyBroker<Message> broker() {
        return broker;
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
}
