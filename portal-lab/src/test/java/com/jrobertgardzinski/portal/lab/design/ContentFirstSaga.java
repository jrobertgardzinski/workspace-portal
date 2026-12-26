package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureOutcome;
import com.jrobertgardzinski.collections.closure.CollectionsClosureParticipant;
import com.jrobertgardzinski.comments.closure.CommentsClosureParticipant;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.closure.MemesClosureParticipant;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryInbox;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Design B, today's saga: offboarding opens a case on identity's fact and commands every
 * participant to hide the leaver's share; each confirms; the last confirmation completes the case,
 * which commands the erasure and tells identity the portal is clean. The real scenarios and the
 * real participants, on records; what production keeps in application and infrastructure is the
 * lab's own glue ({@link OffboardingGlue}, {@link SagaAnnouncerOnRecords}, and the participants'
 * readers here).
 *
 * <p>Identity is in play ({@link #closing}, stage 3): the product's ContentPurge for B is
 * {@code AccountDeletionOrchestrator}, package-private in security-infrastructure, so the lab's is
 * the same few lines over {@code BeginAccountDeletion} with the portal awaited; the verdict comes
 * back through {@link IdentityGlue}. Or identity is played by hand, as portal-specs'
 * {@code ClosureArchitecture} plays it (stage 2's checkpoint): the caller announces the fact
 * ({@link #identityClosesTheAccountOf}) and reads the verdicts identity was given
 * ({@link #verdicts()}).
 */
public final class ContentFirstSaga {

    public static final String NAME = "B";

    /** The participants offboarding waits for, in the order the glue addresses them. */
    public static final List<String> PARTICIPANTS = List.of(Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS);

    /** Identity's consumer group on the verdicts' topic. */
    public static final String IDENTITY_GROUP = "security";

    private final World world;
    private final FakeSagaStore sagas;
    private final List<Message.Verdict> heardByIdentity = new ArrayList<>();
    private final List<Object> identityAnswered = new ArrayList<>();
    private final InMemoryInbox inbox;

    private ContentFirstSaga(World world, UnaryOperator<Message.AccountDeletionRequested> factOnTheWayIn,
                    boolean identityInPlay, boolean asksWhetherTheMarkLeft) {
        this.world = world;
        Wire wire = world.wire();

        // ---- offboarding: its scenarios, each in a transaction of its database, saying what they
        // say through the port into an outbox in that same database
        FakeTransactions database = world.architecture().database(Parts.OFFBOARDING);
        this.sagas = new FakeSagaStore(database);
        InMemoryOutbox<Wire.Post> outbox = new InMemoryOutbox<>(database, wire.topics());
        SagaAnnouncer announcer = new SagaAnnouncerOnRecords(outbox::append,
                asksWhetherTheMarkLeft ? SagaAnnouncerOnRecords.markUnsentOn(wire) : (sagaId, userId) -> false);
        Set<String> participants = Set.copyOf(PARTICIPANTS);
        OffboardingGlue glue = new OffboardingGlue(
                new OpenOffboarding(new BeginOffboarding(sagas, participants), announcer, world.clock()),
                new RecordPurgeConfirmation(new RecordConfirmation(sagas, participants), announcer, world.clock()),
                world.architecture().runner(Parts.OFFBOARDING));
        // and its sweeper, on the schedule: a case unanswered for 120 s is re-commanded, three
        // times, then given up — unless its MARK has not left yet
        SweepOverdueSagas sweeper = new SweepOverdueSagas(
                new SweepOverdue(sagas, SweepOverdue.DEFAULT_PURGE_TIMEOUT), announcer, world.clock());
        world.everyTick(() -> world.architecture().runner(Parts.OFFBOARDING).run(sweeper, new SweepOverdueSagas.Input()));
        wire.consume(Parts.OFFBOARDING, Wire.SECURITY_EVENTS, post -> glue.handle(OffboardingGlue.SECURITY,
                post.message() instanceof Message.AccountDeletionRequested fact ? factOnTheWayIn.apply(fact) : post.message()));
        // which arrival is whose is the topic's to say, as SagaTopics#senderOf says it
        wire.consume(Parts.OFFBOARDING, Wire.MEMES_EVENTS, post -> glue.handle(Parts.MEMES, post.message()));
        wire.consume(Parts.OFFBOARDING, Wire.COMMENTS_EVENTS, post -> glue.handle(Parts.COMMENTS, post.message()));
        wire.consume(Parts.OFFBOARDING, Wire.COLLECTIONS_EVENTS, post -> glue.handle(Parts.COLLECTIONS, post.message()));

        participantsReadCommands(world);

        // ---- identity: it settles its deletion on the verdict, once per message id, on a runner
        // with an inbox in its own database — or, played by hand, it only listens
        FakeTransactions identity = world.identity().database();
        this.inbox = identityInPlay ? new InMemoryInbox(identity) : null;
        IdentityGlue settle = identityInPlay
                ? new IdentityGlue(world.identity().completePurge(), world.identity().compensatePurge(),
                        new OrchestrationRunner(identity, OrchestrationListener.NONE, inbox))
                : null;
        wire.consume(IDENTITY_GROUP, Wire.OFFBOARDING_EVENTS, post -> {
            if (post.message() instanceof Message.Verdict verdict) {
                heardByIdentity.add(verdict);
            }
            if (settle != null) {
                settle.handle(post.message()).ifPresent(identityAnswered::add);
            }
        });
    }

    /** Stage 3: the whole saga, identity included; {@code Run} hands this to the product's scenario. */
    public static ContentPurge closing(World world) {
        return withIdentityInPlay(world).purge();
    }

    /** The same, for a test that wants to look at the design afterwards. */
    public static ContentFirstSaga withIdentityInPlay(World world) {
        return new ContentFirstSaga(world, UnaryOperator.identity(), true, true);
    }

    /**
     * A control: B whose announcer answers no when the sweeper asks whether a case's MARK is still
     * unsent, as {@code RenderingAnnouncer} does — the sweeper then judges a case nobody was told of.
     */
    public static ContentFirstSaga notAskingWhetherTheMarkLeft(World world) {
        return new ContentFirstSaga(world, UnaryOperator.identity(), true, false);
    }

    /**
     * The ContentPurge identity begins with: {@code AccountDeletionOrchestrator}'s, which only
     * begins the deletion with the portal awaited and logs the answer.
     */
    public ContentPurge purge() {
        return closure -> world.identity().beginAccountDeletion(true).execute(closure);
    }

    /** Stage 2: offboarding and the participants; the caller plays identity. */
    public static ContentFirstSaga withIdentityPlayedByHand(World world) {
        return new ContentFirstSaga(world, UnaryOperator.identity(), false, true);
    }

    /**
     * The same, with the fact changed on its way into offboarding's glue — a broken mapping, for
     * the case that shows the checkpoint can go red.
     */
    public static ContentFirstSaga withIdentityPlayedByHand(World world, UnaryOperator<Message.AccountDeletionRequested> factOnTheWayIn) {
        return new ContentFirstSaga(world, factOnTheWayIn, false, true);
    }

    /**
     * Identity closes the account and says so on its topic, shaped as {@code OutboxClosureAnnouncer}
     * shapes it. Deterministic ids, so a seed replays the same run.
     */
    public void identityClosesTheAccountOf(Email email, UserId leaver) {
        String address = email.value();
        world.wire().topics().enqueue(new Wire.Post(Wire.SECURITY_EVENTS, address, new Message.AccountDeletionRequested(
                nameOf("fact:" + address), nameOf("security-saga:" + address), address, leaver.toString(),
                ClosureInitiator.SELF.wire(), null)));
    }

    /** Offboarding's cases. */
    public FakeSagaStore sagas() {
        return sagas;
    }

    /** What identity's scenarios answered, verdict by verdict, duplicates included. */
    public List<Object> identityAnswered() {
        return List.copyOf(identityAnswered);
    }

    /** The verdicts whose scenario committed, by message id; empty when identity is played by hand. */
    public Set<String> settledVerdicts() {
        return inbox == null ? Set.of() : inbox.handled();
    }

    /** The type of every verdict identity was given, duplicates included. */
    public List<String> verdicts() {
        return heardByIdentity.stream().map(Message.Verdict::type).toList();
    }

    /**
     * The participants, each reading the command as its deployed listener does: the same three for
     * B and B′, which differ only in who commands what, and when.
     */
    static void participantsReadCommands(World world) {
        MemesClosureParticipant memes = world.memes().closureParticipant();
        world.wire().consume(Parts.MEMES, Wire.CONTENT_COMMANDS, post -> commandFor(Parts.MEMES, post).ifPresent(memes::handle));
        CommentsClosureParticipant comments = world.comments().closureParticipant();
        world.wire().consume(Parts.COMMENTS, Wire.CONTENT_COMMANDS, post -> commandFor(Parts.COMMENTS, post).ifPresent(comments::handle));
        CollectionsClosureParticipant collections = world.collections().closureParticipant();
        world.wire().consume(Parts.COLLECTIONS, Wire.CONTENT_COMMANDS, post -> commandFor(null, post).ifPresent(command -> {
            // no outbox, so the word goes out after the work, from the consumer: a mark that
            // committed with its word unsent is redelivered and re-marked (PurgeCommandsConsumer)
            if (collections.handle(command) instanceof ClosureOutcome.Reserved(int reserved)) {
                world.wire().topics().enqueue(new Wire.Post(Wire.COLLECTIONS_EVENTS, command.sagaId(),
                        new Message.Confirmation(command.sagaId(), command.userId().toString(), reserved)));
            }
        }));
    }

    /**
     * The command as the deployed listeners read it; {@code axis} names whose rule the policy would
     * be searched for, and null is collections, which reads none. The pilot's closures carry no
     * policy: reading one needs JSON, which the boundary bans.
     */
    static Optional<ClosureCommand> commandFor(String axis, Wire.Post post) {
        if (!(post.message() instanceof Message.Command command)) {
            return Optional.empty();
        }
        if (axis != null && command.policy() != null) {
            throw new UnsupportedOperationException("a rule per axis is read out of JSON, which the lab's boundary bans");
        }
        return Optional.of(new ClosureCommand(
                textOf(command.type()),
                textOf(command.sagaId()),
                ClosureCommand.userIdOf(command.userId()).orElse(null),
                textOf(command.initiatedBy()),
                Optional.empty()));
    }

    private static String textOf(String raw) {
        return raw == null ? "" : raw;
    }

    private static String nameOf(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
