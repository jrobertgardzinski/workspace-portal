package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.offboarding.application.Routers;
import com.jrobertgardzinski.identity.UserId;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.closure.ClosureConfirmation;
import com.jrobertgardzinski.closure.ClosureConfirmations;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.closure.ClosureOutcome;
import com.jrobertgardzinski.closure.ClosureParticipant;
import com.jrobertgardzinski.collections.closure.CollectionsClosureParticipant;
import com.jrobertgardzinski.comments.closure.CommentsClosureParticipant;
import com.jrobertgardzinski.memes.closure.MemesClosureParticipant;
import com.jrobertgardzinski.portal.races.Scheduler;
import com.jrobertgardzinski.portal.races.Wire;
import com.jrobertgardzinski.portal.world.FakeFavourites;
import com.jrobertgardzinski.portal.world.Identities;
import com.jrobertgardzinski.portal.deletion.DeletionInOneProcess;
import com.jrobertgardzinski.portal.world.Portal;
import com.jrobertgardzinski.portal.world.Snapshot;
import com.jrobertgardzinski.portal.world.FakeComments;
import com.jrobertgardzinski.portal.world.FakeMemes;
import com.jrobertgardzinski.offboarding.application.Destination;
import com.jrobertgardzinski.offboarding.application.EventsRouter;
import com.jrobertgardzinski.offboarding.application.RenderingAnnouncer;
import com.jrobertgardzinski.offboarding.application.SagaMessage;
import com.jrobertgardzinski.offboarding.application.SagaMessages;
import com.jrobertgardzinski.offboarding.application.Source;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The account-closure saga in one process: the real {@link EventsRouter}, the real three
 * participants over {@link Portal}'s rows, and a {@link Wire} in place of the broker. Nothing
 * is reordered, duplicated or dropped at random; {@link #silence} is the only failure staged.
 *
 * <p>This class is the saga's BUS. The portal it drives is {@link Portal}, and the deletion
 * cascade acts on the SAME rows, so this class holds that bus too ({@link #cascade}) rather than
 * letting a second {@code new Portal()} pretend the two protocols meet nowhere. There is no
 * orchestrator over there to share — only the rows, and the wire they both travel on.
 *
 * <p>One wire, two protocols, and the lanes keep them apart exactly as far as production does:
 * a command and its confirmations are ordered against each other, a cascade is ordered within one
 * meme, and NOTHING orders the two against each other. {@link #everyPartAnswers()} drains the
 * saga's lanes only — the cascade it set off is still in the air, and a scenario that wants it
 * delivered says so ({@link #cascadeReachesEveryPart}).
 */
public final class ClosureInOneProcess {

    static final String MEMES = "memes";
    static final String COMMENTS = "comments";
    static final String COLLECTIONS = "collections";

    /** Every command the saga sends rides this one, keyed by the leaver — {@code SagaTopics}. */
    public static final String CONTENT_COMMANDS = "content-commands";

    /** The single verdict identity waits for. */
    public static final String OFFBOARDING_EVENTS = "offboarding-events";

    /**
     * What identity announces a closure on, keyed by the leaver — the record that OPENS a case.
     *
     * <p>It used to be no record at all: a step called {@code router.handle(SECURITY, fact)}
     * straight, so the one delivery the orchestrator's own transaction could fail was the one
     * delivery that had no transaction. A request from outside is a record like any other.
     */
    public static final String SECURITY_EVENTS = "security-events";

    /** One per participant, keyed by the saga it echoes — {@code PurgeConfirmations}. */
    public static String confirmationsOf(String participant) {
        return participant + "-purge-events";
    }

    /** The orchestrator is a consumer like any other, and its own group. */
    private static final String ORCHESTRATOR = "offboarding";

    private static final String SECURITY = "security";

    /** Everything that is not the cascade — what {@link #everyPartAnswers()} drains. */
    public static final Predicate<Wire.Lane> SAGA = lane -> !DeletionInOneProcess.CASCADE.test(lane);

    /**
     * The lanes whose consumer does its work inside a transaction that could fail — the only
     * records a runner may sensibly stage a rollback for — and, since every such consumer in the
     * architecture writes its records to an OUTBOX TABLE inside that transaction, the only records a
     * death after the commit can strand for the relay.
     *
     * <p>Four of the six consumers: the two participants that owe the orchestrator a confirmation
     * ({@code AtomicClosureParticipant}, through {@code SpringOutbox} and a republisher), the
     * cascade's comments hop, which deletes a thread and announces what it deleted in one unit of
     * work, and the orchestrator, whose scenarios say their words through the kernel's outbox.
     * Collections is deliberately absent on both protocols — it has no outbox to write into and so
     * no transaction to share.
     *
     * <p>Until 2026-11-28 the orchestrator was transactional WITHOUT an outbox, and a second
     * predicate kept the two kinds apart: its loop and its sweeper sent straight to the broker and
     * marked the saga once the send was proven, so a death before the send LOST the records, and
     * the next sweep re-issued them. Modelling those as relayable rows then staged a failure the
     * deployed loop could not have. It is the failure it has now, so the two predicates became one.
     */
    public static final Predicate<Wire.Lane> TRANSACTIONAL = lane ->
            (CONTENT_COMMANDS.equals(lane.topic())
                    && (MEMES.equals(lane.group()) || COMMENTS.equals(lane.group())))
                    || (DeletionInOneProcess.MEMES_EVENTS.equals(lane.topic())
                    && DeletionInOneProcess.COMMENTS.equals(lane.group()))
                    || ORCHESTRATOR.equals(lane.group());

    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(2);

    private final ObjectMapper mapper = new ObjectMapper();

    private final Portal world = new Portal();

    /** The transport both protocols travel on: one broker, many lanes. */
    private final Wire wire = new Wire();

    /**
     * The OTHER protocol, over the same rows and the same wire. {@code PurgeUserContent} announces
     * every meme it destroys, and in the deployed stack that announcement is a {@code MEME_DELETED}
     * on the cascade's topic — so one account closure starts N cascades, after the pivot, with
     * nobody orchestrating them and nothing to compensate with. A mock here made that seam
     * unstatable: the rule {@code anonymise} and the rule {@code delete} looked identical to
     * everything outside the memes part.
     *
     * <p>It is NOT drained by {@link #everyPartAnswers}. The saga is finished the moment the last
     * confirmation lands; the cascade it set off is still in the air, and a scenario that wants
     * it delivered says so ({@link #cascadeReachesEveryPart}).
     */
    private final DeletionInOneProcess cascade = new DeletionInOneProcess(world, wire);

    // the steps read the portal through this class; the rows themselves are the world's
    final com.jrobertgardzinski.memes.domain.FakeVoteRepository memeVotes = world.memeVotes;
    final com.jrobertgardzinski.comments.domain.FakeCommentVotes commentVotes = world.commentVotes;
    public final FakeMemes memes = world.memes;
    public final FakeComments comments = world.comments;
    public final FakeFavourites favourites = world.favourites;

    private final FakeSagaStore sagas = new FakeSagaStore();
    private final EventsRouter router;
    private final MemesClosureParticipant memesParticipant;
    private final CommentsClosureParticipant commentsParticipant;
    private final CollectionsClosureParticipant collectionsParticipant;

    private final List<JsonNode> toSecurity = new ArrayList<>();

    /** The reservation each part last confirmed — the only count that ever leaves the portal. */
    private final Map<String, Integer> confirmedBy = new LinkedHashMap<>();

    /**
     * The same counts, addressed by WHOSE closure they were. Two people can be leaving at once —
     * their sagas ride different partitions and nothing orders them — and a map keyed by the part
     * alone would answer with whichever of the two happened to speak first, which is not a fact
     * about the portal but a fact about the schedule.
     */
    private final Map<String, Integer> confirmedFor = new LinkedHashMap<>();

    /** Whose closure, and whose part, each of those keys is — so the key can be asked again later. */
    private final Map<String, UserId> spokenOf = new LinkedHashMap<>();

    /**
     * Whether a closure request arrives as a RECORD on its own lane, or is handed to the
     * orchestrator where it is announced.
     *
     * <p>A record is the faithful answer and it is off by default, which is a cost decision written
     * down rather than an oversight: with the request on a lane the clock can tick before it
     * arrives, and a seed with a held participant then ends in as many states as there are ways to
     * spend its patience — all of them "nothing has happened yet" and none of them a decision the
     * portal made. Seeds that want to fail the opening transaction ask for it.
     */
    private boolean requestsAreRecords;

    /** Told whenever a part answers, so a race runner can hold it to what it said. */
    private Confirming watcher = (participant, leaver, reserved) -> { };

    /** What a part said it had reserved, and to whom, at the instant it said it. */
    @FunctionalInterface
    public interface Confirming {
        void answered(String participant, UserId leaver, int reserved);
    }

    public ClosureInOneProcess() {
        // the saga table is this world's row too, and a rollback has to put it back
        world.alsoRestoring(this::sagaRowsNow);
        Set<String> participants = Set.of(MEMES, COMMENTS, COLLECTIONS);
        // what the case says goes through the real port, spelt by the real SagaMessages, into this
        // world's outbox: the unit of work it is said in decides whether it ever leaves
        router = Routers.over(
                new BeginOffboarding(sagas, participants),
                new RecordConfirmation(sagas, participants),
                new DecideByAccountFate(sagas),
                new SweepOverdue(sagas, PURGE_TIMEOUT),
                new RenderingAnnouncer(new SagaMessages(mapper), this::said, this::markStillWaiting),
                mapper, world.clock());

        memesParticipant = world.memesClosure(outboxOf(MEMES), cascade.memeEvents());
        commentsParticipant = world.commentsClosure(outboxOf(COMMENTS), cascade.commentEvents());
        collectionsParticipant = world.collectionsClosure();
    }

    /** Every hop of every cascade this closure set off hears it — which nobody waits for. */
    public void cascadeReachesEveryPart() {
        cascade.everyHopAnswers();
    }

    /** Somebody takes a meme down while the saga is mid-flight. */
    public void takeDown(String memeId) {
        cascade.takeDown(memeId);
    }

    /** Was anything announced at all — the difference between a meme deleted and one anonymised. */
    public boolean cascadeIsInFlight() {
        return cascade.somethingIsInFlight();
    }

    public void silence(String participant) {
        wire.hold(participant);
    }

    public void securityAnnouncesClosureOf(String email, String initiatedBy, String policyJson) {
        String fact = "{\"id\":\"" + UUID.nameUUIDFromBytes(("fact:" + email).getBytes())
                + "\",\"type\":\"" + ClosureMessages.ACCOUNT_DELETION_REQUESTED + "\","
                + "\"email\":\"" + email + "\","
                + "\"" + ClosureMessages.Field.USER_ID + "\":\"" + Identities.idOf(email) + "\","
                + "\"" + ClosureMessages.Field.INITIATED_BY + "\":\"" + initiatedBy + "\""
                + (policyJson == null ? "" : ",\"" + ClosureMessages.Field.POLICY + "\":" + policyJson)
                + ",\"version\":1}";
        if (requestsAreRecords) {
            wire.enqueue(new Wire.Lane(SECURITY_EVENTS, email, ORCHESTRATOR),
                    "a closure of " + email + " is announced",
                    () -> world.unitsOfWork().run(
                            () -> router.handle(Source.SECURITY, fact)));
            return;
        }
        world.unitsOfWork().run(() -> router.handle(Source.SECURITY, fact));
    }

    /** The requests after this one arrive as records on their own lane — see the field's javadoc. */
    public void deliverRequestsAsRecords() {
        requestsAreRecords = true;
    }

    /** Each charged re-command buys the silent part another timeout; spend the budget, then the one that gives up. */
    void givesUpWaiting() {
        for (int attempt = 0; attempt <= SweepOverdue.DEFAULT_MAX_RETRIES; attempt++) {
            waitsAndAsksAgain();
        }
    }

    /**
     * One timeout spent and one re-command sent — a retry, not a capitulation. What it buys a
     * scenario is a GAP: between the mark and the closure there is now a moment the specs can put
     * something in, which is where the two protocols actually collide.
     */
    void waitsAndAsksAgain() {
        sweep();
        everyPartAnswers();
    }

    /**
     * The clock reaches the timeout and the sweeper runs — and nothing else. Split out of
     * {@link #waitsAndAsksAgain} because a sweep is one STEP of the transport, and a runner that
     * always followed it with a full drain could never ask what happens when a late confirmation
     * and the verdict are in the air at the same time.
     */
    public void sweep() {
        // the clock moves whatever happens next: a transaction that does not commit does not give
        // the time back, and the next tick finds the same cases overdue
        world.windForward(PURGE_TIMEOUT.plusSeconds(1));
        // the sweeper's own unit of work: what it selects, the retries it charges and the records it
        // produces are one transaction, exactly as the participants' work and word are — and the
        // scenario charges its own retries now, in that transaction, where this used to do it
        world.unitsOfWork().run(router::sweepOverdue);
    }

    /** The part comes back — a restarted consumer, which is how a silence ends in production. */
    public void hearsAgain(String participant) {
        wire.release(participant);
    }

    /**
     * Drains the saga's lanes: commands reach the parts, confirmations reach the orchestrator, and
     * whatever it answers joins the wire. {@link Scheduler#FIFO} is the order the old
     * {@code while (!inFlight.isEmpty())} loop produced.
     */
    public void everyPartAnswers() {
        everyPartAnswers(Scheduler.FIFO);
    }

    /** The same, in whatever order is asked for — what the races next door vary. */
    public void everyPartAnswers(Scheduler scheduler) {
        wire.drain(scheduler, SAGA);
    }

    /**
     * One sentence of the saga becomes one step per consumer group. A command has three —
     * production runs the three participants in three groups and orders them against each other in
     * no way at all — and a verdict has one, security's. Each is an outbox row of the unit of work
     * it is said in ({@link UnitsOfWork#onCommit}), so it leaves when that commits, waits for the
     * relay when the process dies after the commit, and never leaves a unit that rolled back.
     *
     * <p>Until 2026-11-28 the router answered with these records after its scenario, this method
     * took them, and the verdict's saga was marked announced at the moment it was SENT — copying
     * {@code KafkaLoop#settleDeliveries}, because the deployed loop kept that promise and the sweeper
     * re-published whatever never got the mark. The scenarios say their words inside their
     * transaction now, through the port, and there is no mark to copy.
     */
    private void said(SagaMessage message) {
        if (message.destination() == Destination.SECURITY) {
            JsonNode verdict = read(message.payload());
            String label = "verdict " + verdict.path(ClosureMessages.Field.TYPE).asText();
            world.unitsOfWork().onCommit(label, () -> wire.enqueue(
                    new Wire.Lane(OFFBOARDING_EVENTS, message.key(), SECURITY), label,
                    () -> identityHears(verdict)));
            return;
        }
        JsonNode command = read(message.payload());
        String type = command.path(ClosureMessages.Field.TYPE).asText();
        for (String participant : List.of(MEMES, COMMENTS, COLLECTIONS)) {
            String label = type + " → " + participant;
            Wire.Lane lane = new Wire.Lane(CONTENT_COMMANDS, message.key(), participant);
            Runnable reaches = () -> commandReaches(participant, command);
            world.unitsOfWork().onCommit(label, message.key(), () -> {
                if (ClosureMessages.PURGE_USER_CONTENT.equals(type)) {
                    wire.enqueue(lane, label, reaches);
                } else {
                    wire.enqueueUnlessRepeated(lane, label, reaches);
                }
            });
        }
    }

    /**
     * What the deployed adapter answers with an unpublished row: a mark of this case, under the
     * key the saga sends it with, still sits in this world's outbox — written by the unit of work
     * now running, or left there by a process that died after its commit.
     */
    private boolean markStillWaiting(UUID sagaId, UUID userId) {
        return world.unitsOfWork().holdsUnsent(SagaMessages.keyOf(sagaId, userId),
                what -> what.startsWith(SagaMessages.MARK_COMMAND + " "));
    }

    /**
     * The port an atomic participant confirms through — its outbox.
     *
     * <p>The record is written INSIDE the unit of work that hid the rows, and leaves with it or not
     * at all. Until 29.09.2026 this was {@code (sagaId, leaver, reserved) -> { }} and the bus built
     * the confirmation itself out of the count the participant returned — which cannot come apart
     * from the mark no matter what fails, and so made the one failure
     * {@code AtomicClosureParticipant} exists to prevent unstatable here.
     */
    private ClosureConfirmations outboxOf(String participant) {
        return (sagaId, leaver, reserved) -> {
            // asked HERE, where the word is written, and not where the record is sent. With an
            // outbox those are two different moments on purpose: the row is written inside the
            // transaction that hid the rows, and the relay sends it whenever it comes round — by
            // which time the erasure may have taken every row the word was about. Asking the law
            // at the relay called that a part confirming more than it held, which is the outbox
            // working rather than a part lying
            watcher.answered(participant, leaver, reserved);
            world.unitsOfWork().onCommit("confirmation from " + participant,
                    () -> confirms(participant, sagaId, leaver, reserved));
        };
    }

    /**
     * The part hears its command. The two atomic parts confirm from inside their own unit of work
     * through {@link #outboxOf}; collections confirms through its CONSUMER, which is this bus,
     * because it has no outbox to write into and so no transaction to share.
     */
    private void commandReaches(String participant, JsonNode command) {
        ClosureCommand parsed = parsed(participant, command);
        ClosureOutcome outcome = axisOf(participant).handle(parsed);
        if (COLLECTIONS.equals(participant)
                && outcome instanceof ClosureOutcome.Reserved(int reserved)) {
            // no outbox here, so writing the word and sending it are the same instant
            watcher.answered(participant, parsed.userId(), reserved);
            confirms(participant, parsed.sagaId(), parsed.userId(), reserved);
        }
    }

    /**
     * What a part said it reserved, on its way to the orchestrator. Called from inside the unit of
     * work's commit for the two atomic parts and straight from the delivery for collections — which
     * is the difference between the two kinds of participant, and the only place it shows.
     */
    private void confirms(String participant, String sagaId, UserId leaver, int reserved) {
        // the FIRST one: a re-commanded MARK finds everything already reserved and confirms 0,
        // which is idempotence working, not the count the saga was advanced on
        confirmedBy.putIfAbsent(participant, reserved);
        confirmedFor.putIfAbsent(leaver + "/" + participant, reserved);
        spokenOf.putIfAbsent(leaver + "/" + participant, leaver);
        String confirmation = written(new ClosureConfirmation(sagaId, leaver, reserved).fields());
        wire.enqueue(new Wire.Lane(confirmationsOf(participant), sagaId, ORCHESTRATOR),
                "confirmation from " + participant,
                // the orchestrator's own unit of work: the saga row it advances and the commands
                // and verdicts it produces are one transaction, as SagaOutbox makes them
                () -> world.unitsOfWork().run(
                        () -> router.handle(Source.participant(participant), confirmation)));
    }

    /** Everything is hidden, so identity deletes the account and says so; the answer opens the erasure. */
    private void identityHears(JsonNode verdict) {
        toSecurity.add(verdict);
        if (!ClosureMessages.PORTAL_CONTENT_PURGED.equals(verdict.path(ClosureMessages.Field.TYPE).asText())) {
            return;
        }
        String caseId = verdict.path(ClosureMessages.Field.CASE_ID).asText();
        String answer = written(Map.of(
                "id", UUID.nameUUIDFromBytes(("gone:" + caseId).getBytes()).toString(),
                ClosureMessages.Field.TYPE, ClosureMessages.ACCOUNT_GONE,
                ClosureMessages.Field.CASE_ID, caseId,
                "version", 1));
        wire.enqueue(new Wire.Lane(SECURITY_EVENTS, verdict.path("email").asText(), ORCHESTRATOR),
                "identity says the account is gone",
                () -> world.unitsOfWork().run(() -> router.handle(Source.SECURITY, answer)));
    }

    /** Built from the same record the deployed participants read, so this transport cannot carry a different message. */
    private ClosureCommand parsed(String participant, JsonNode command) {
        String type = command.path(ClosureMessages.Field.TYPE).asText();
        String sagaId = command.path(ClosureMessages.Field.SAGA_ID).asText();
        String initiatedBy = command.path(ClosureMessages.Field.INITIATED_BY).asText();
        JsonNode rule = command.path(ClosureMessages.Field.POLICY).path(participant);
        UserId leaver = ClosureCommand.userIdOf(command.path(ClosureMessages.Field.USER_ID).asText(null)).orElse(null);
        return new ClosureCommand(type, sagaId, leaver, initiatedBy,
                rule.isMissingNode() ? Optional.empty() : Optional.of(rule.asText()));
    }

    // one vocabulary for all three since 28.09.2026: this used to be three fully-qualified
    // ClosureOutcome.Reserved patterns, one per service, in a switch that existed only because
    // the three said the same thing in three types
    private ClosureParticipant axisOf(String participant) {
        return switch (participant) {
            case MEMES -> memesParticipant;
            case COMMENTS -> commentsParticipant;
            case COLLECTIONS -> collectionsParticipant;
            default -> throw new IllegalStateException("no such participant: " + participant);
        };
    }

    private String written(Map<String, Object> fields) {
        try {
            return mapper.writeValueAsString(fields);
        } catch (Exception impossible) {
            throw new IllegalStateException("could not serialise a confirmation", impossible);
        }
    }

    /** What this part told the orchestrator it had reserved, the first time it answered. */
    int confirmedBy(String participant) {
        Integer said = confirmedBy.get(participant);
        if (said == null) {
            throw new IllegalStateException(participant + " never confirmed anything");
        }
        return said;
    }

    List<JsonNode> saidToSecurity() {
        return List.copyOf(toSecurity);
    }

    /**
     * How many rows this part is holding reserved for this person RIGHT NOW — what a confirmation
     * can be held against. A part may truthfully confirm fewer (a re-commanded MARK finds
     * everything already marked and answers 0); it may never truthfully confirm more.
     */
    public int reservedOn(String participant, UserId leaver) {
        return switch (participant) {
            case MEMES -> memes.pendingOf(leaver).size();
            case COMMENTS -> comments.pendingOf(leaver).size();
            case COLLECTIONS -> favourites.pendingOf(leaver).size();
            default -> throw new IllegalStateException("no such participant: " + participant);
        };
    }

    /**
     * How many rows of this person's that part still holds at all, reserved or not — what tells a
     * reservation somebody ELSE destroyed from one that came apart from its word.
     */
    public int heldOn(String participant, UserId leaver) {
        return switch (participant) {
            case MEMES -> memes.heldBy(leaver).size();
            case COMMENTS -> comments.heldBy(leaver).size();
            case COLLECTIONS -> favourites.heldBy(leaver).size();
            default -> throw new IllegalStateException("no such participant: " + participant);
        };
    }

    /** The same, for every key of {@link #confirmations()}. */
    public Map<String, Integer> rowsBehindConfirmations() {
        Map<String, Integer> held = new LinkedHashMap<>();
        confirmedFor.keySet().forEach(key -> {
            UserId leaver = spokenOf.get(key);
            String participant = key.substring(key.lastIndexOf('/') + 1);
            held.put(key, leaver == null ? 0 : heldOn(participant, leaver));
        });
        return held;
    }

    /** What each part said it had reserved, the first time it answered — part of an outcome. */
    public Map<String, Integer> confirmations() {
        return Map.copyOf(confirmedFor);
    }

    /**
     * What the part behind each key of {@link #confirmations()} is holding reserved RIGHT NOW —
     * the other side of the same word, for the law that asks whether the two agree.
     */
    public Map<String, Integer> reservationsBehindConfirmations() {
        Map<String, Integer> held = new LinkedHashMap<>();
        confirmedFor.keySet().forEach(key -> {
            UserId leaver = spokenOf.get(key);
            String participant = key.substring(key.lastIndexOf('/') + 1);
            held.put(key, leaver == null ? 0 : reservedOn(participant, leaver));
        });
        return held;
    }

    /** Every verdict security was given, by type — what a fingerprint reads of the saga. */
    public List<String> verdicts() {
        return toSecurity.stream()
                .map(said -> said.path(ClosureMessages.Field.TYPE).asText())
                .toList();
    }

    /**
     * The saga rows as they are now, and the way back to them. The store never changes a row in
     * place — every transition puts a new one under the same id — so the rows read here ARE the
     * state to go back to, and going back is putting them back.
     *
     * <p>A case OPENED inside the failed transaction is forgotten, row and fact claim together, so
     * redelivering the announcement opens it again. That is what {@code FakeSagaStore#forget}
     * exists for: this class stages its transactions as snapshots of the whole world rather than
     * opening them in the database the store was built on, while the JDBC twin gets the same thing
     * for nothing, since a transaction that does not commit takes its INSERT along.
     */
    private Snapshot sagaRowsNow() {
        List<FakeSagaStore.Saga> then = sagas.all();
        Set<java.util.UUID> thereThen = then.stream().map(saga -> saga.id)
                .collect(java.util.stream.Collectors.toSet());
        return () -> {
            // a case OPENED by the transaction that failed is a case that was never opened
            sagas.all().stream().map(saga -> saga.id).filter(id -> !thereThen.contains(id))
                    .toList().forEach(sagas::forget);
            then.forEach(sagas::putBack);
        };
    }

    /** The world both protocols act on. */
    public Portal world() {
        return world;
    }

    /** The transport itself — what a race runner schedules. */
    public Wire wire() {
        return wire;
    }

    /** The cascade this closure sets off, for a runner that wants to drain it a step at a time. */
    public DeletionInOneProcess cascade() {
        return cascade;
    }

    public void watch(Confirming watcher) {
        this.watcher = watcher;
    }

    private JsonNode read(String payload) {
        try {
            return mapper.readTree(payload);
        } catch (Exception unreadable) {
            throw new IllegalStateException("the portal published something unreadable: " + payload,
                    unreadable);
        }
    }
}
