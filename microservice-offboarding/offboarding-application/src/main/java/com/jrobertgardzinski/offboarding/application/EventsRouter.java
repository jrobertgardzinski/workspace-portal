package com.jrobertgardzinski.offboarding.application;

import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.envelope.Masked;
import com.jrobertgardzinski.envelope.Envelope;
import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SettleContent;
import com.jrobertgardzinski.offboarding.domain.Observation;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

/**
 * The saga's switchboard, pure and broker-free so the Gherkin scenarios and the pact tests drive
 * it directly. In: security's {@code ACCOUNT_DELETION_REQUESTED} fact,
 * its {@code ACCOUNT_GONE} or {@code ACCOUNT_STAYS} answer, and the participants'
 * {@code USER_CONTENT_PURGED} confirmations (each named by the {@link Source} it came from — the
 * adapter decides what a source is), and the sweeper's tick. Each goes to its one scenario, which
 * the runner runs in one transaction, and what the case says back — the commands to the
 * participants, the single outcome security waits for — is said by the scenario through the
 * {@code SagaAnnouncer} port inside that transaction, spelt by {@link SagaMessages}. The leaver's
 * policy choices ride the command verbatim — their vocabulary belongs to the content services,
 * this one only ferries — and are stored with the saga so the sweeper's re-command repeats them
 * instead of a bare default.
 *
 * <p>Records that cannot possibly be routed — no parsable id on a fact, a present-but-unparseable
 * sagaId on a confirmation, no email anywhere — are poison pills: logged and dropped, exactly
 * like malformed JSON, so one bad record can never wedge the topic behind it.
 *
 * <p>Until 2026-11-28 the router answered every message with a list of messages to send, built
 * from the scenario's result after its transaction had committed, and the Kafka loop kept the
 * delivery promise around them: send, mark the saga announced once the broker had the outcome,
 * charge a retry once its re-command had landed, and leave the sweep to re-send whatever never
 * got its mark. Those words are said inside the transaction now, so the router answers nothing; it
 * routes, and it says in the log what the case did.
 */
public class EventsRouter {

    /**
     * The cap on the leaver's policy object, serialised (UTF-8 bytes): this service only FERRIES
     * the policy — it never reads it — so an absurdly large blob would ride into every saga row
     * (stored verbatim for the sweeper's re-command) and every re-commanded purge without limit.
     * Past the cap the saga proceeds WITHOUT the policy (the participants' defaults), exactly
     * like an unreadable stored policy: WARN, never a dropped saga and never a wedge.
     */
    static final int MAX_POLICY_BYTES = 8 * 1024;

    private static final Logger LOG = LoggerFactory.getLogger(EventsRouter.class);

    private final OpenOffboarding open;
    private final RecordPurgeConfirmation record;
    private final SettleContent settle;
    private final SweepOverdueSagas sweep;
    private final OrchestrationRunner runner;
    private final ObjectMapper mapper;
    /** Where this router STATES what it noticed; the adapter decides these are counters. */
    private final Observations<Observation> observations;

    public EventsRouter(OpenOffboarding open, RecordPurgeConfirmation record,
                        SettleContent settle, SweepOverdueSagas sweep,
                        OrchestrationRunner runner, ObjectMapper mapper) {
        this(open, record, settle, sweep, runner, mapper, Observations.<Observation>silent());
    }

    /**
     * The same router with somebody listening. Kept as a second constructor rather than a required
     * argument because the facts are the caller's to collect: every test here drives the router
     * unwatched, which is the boundary this design promises and the cheapest possible proof of it.
     *
     * <p>Each door hands its one scenario to {@code runner}, which opens the transaction the
     * scenario runs in; the scenario says what the case says inside it, and answers with what it
     * did, which is what the log reads. The scenarios read the message through suppliers, so
     * reading it is part of the case and not a step before it.
     *
     * <p>The clock this used to take went with the delivery promise: it was here so the loop could
     * stamp a delivered re-command off the same clock the sweep's cutoff came from, and the sweep
     * stamps its own charges now, off one reading of its own clock.
     */
    public EventsRouter(OpenOffboarding open, RecordPurgeConfirmation record,
                        SettleContent settle, SweepOverdueSagas sweep,
                        OrchestrationRunner runner, ObjectMapper mapper,
                        Observations<Observation> observations) {
        this.observations = observations;
        this.open = open;
        this.record = record;
        this.settle = settle;
        this.sweep = sweep;
        this.runner = runner;
        this.mapper = mapper;
    }

    /**
     * Route one message to its scenario, which says whatever the case says in response.
     *
     * <p>{@link Source} rather than a topic name, because which arrival is whose is the
     * deployment's shape and not the saga's: between services an adapter reads it off a topic, in
     * one process off whichever module handed the message over. While this method took a topic, the
     * orchestrator held the topology — and a monolith would have had to invent Kafka topics for a
     * saga talking to itself.
     */
    public void handle(Source source, String payload) {
        Envelope.Result<Envelope> read = Envelope.read(payload, mapper);
        if (!read.errors().isEmpty()) {
            // its SIZE, never its text: an unparsed payload is of unknown shape, so the scrubber
            // has the least idea what it is looking at, and a newline in it would become a new log
            // LINE — a forged ERROR planted in an operator's view
            LOG.warn("dropping an unreadable message from {} ({}): {}", source,
                    Masked.sizeOf(payload), read.errors());
            return;
        }
        Envelope envelope = read.value();
        String type = envelope.type();
        switch (source) {
            case Source.Security ignored when ClosureMessages.ACCOUNT_DELETION_REQUESTED.equals(type) ->
                    onDeletionRequested(envelope);
            case Source.Security ignored when ClosureMessages.ACCOUNT_GONE.equals(type) ->
                    onAccountFate(envelope, AccountFate.GONE);
            case Source.Security ignored when ClosureMessages.ACCOUNT_STAYS.equals(type) ->
                    onAccountFate(envelope, AccountFate.STAYS);
            case Source.Participant participant when ClosureMessages.USER_CONTENT_PURGED.equals(type) ->
                    onConfirmation(envelope, participant.name());
            // the other lifecycle events of whoever sent this share the same road; not ours
            default -> {
            }
        }
    }

    /**
     * The timeout sweep. Overdue sagas get their purge command resent while retries remain; the
     * exhausted ones compensate and announce the failure (naming the participants that DID purge —
     * a partial purge is worth knowing about). The scenario says all of it, in its one transaction;
     * what is left here is to say it in the log.
     *
     * <p>It was the outbox's broom too, until 2026-11-28: finished sagas whose outcome never got its
     * announced mark were re-published from here, the participants' command riding along. An
     * outcome leaves through the outbox now, written in the transaction that finished the saga, so
     * there is nothing left to sweep up.
     */
    public void sweepOverdue() {
        SweepOverdueSagas.Result.Swept swept = switch (runner.run(
                sweep,
                new SweepOverdueSagas.Input())) {
            case SweepOverdueSagas.Result.Swept found -> found;
        };
        for (Retry retry : swept.retries()) {
            LOG.info("purge unconfirmed in time for {}; re-commanding (saga {})",
                    Masked.address(retry.email()), retry.sagaId());
            // the retry repeated the ORIGINAL command: the leaver's policy choices were stored
            // with the saga at start (V3) precisely so a re-commanded purge does not silently
            // fall back to the participants' defaults. Stated only once the tick has committed, and
            // only for a retry the tick actually charged, so the count can never run ahead of the
            // sum of retries in the store
            observations.record(new Observation.PurgeRetryDelivered());
        }
        for (Compensated failed : swept.compensated()) {
            LOG.warn("portal purge overdue for {} despite the retries; compensating and announcing "
                            + "the failure (saga {}, already marked: {})",
                    Masked.address(failed.email()), failed.sagaId(), failed.confirmed());
        }
        if (!swept.compensated().isEmpty()) {
            observations.record(new Observation.SagaCompensated(swept.compensated().size()));
        }
    }

    /**
     * Everything this method used to do before it could think: parse, refuse a poison pill, cap a
     * ferried blob, keep an address out of the log. All of that is the envelope's job now, and what
     * is left below the reads is the saga's own decision.
     *
     * <p>The reasons survived the move; only their code did not. A missing or mangled {@code id} is
     * a poison pill because that id is the REPLAY KEY — inventing one would silently disable the
     * protection that makes a redelivered fact find its own saga. An absent {@code sagaId} is an
     * older producer and degrades; a mangled one drops, because a correlation nobody can match
     * would let a verdict settle the wrong deletion. An oversized {@code policy} is neither: the
     * deletion goes ahead without it.
     */
    private void onDeletionRequested(Envelope fact) {
        OpenOffboarding.Result opened = runner.run(
                open,
                new OpenOffboarding.Input(
                        () -> valueOf(fact.requiredUuid("id")),
                        () -> valueOf(fact.requiredText("email")),
                        () -> valueOf(fact.optionalUuid("sagaId")),
                        () -> policyOf(fact),
                        () -> userIdOf(fact),
                        () -> ClosureInitiator.of(fact.node().path(ClosureMessages.Field.INITIATED_BY).asText()).wire()));
        switch (opened) {
            case OpenOffboarding.Result.Unplaceable unplaceable ->
                    LOG.warn("dropping a deletion fact this service cannot place ({}): {}",
                            unplaceable.refusals(), fact.summary());
            case OpenOffboarding.Result.NoUserId noUserId ->
                    LOG.warn("dropping a deletion fact without a user id ({}): {}", noUserId.refusal(), fact.summary());
            case OpenOffboarding.Result.NothingToAnnounce quiet ->
                    LOG.info("deletion fact for {}: nothing to purge here, and this saga is not this"
                            + " call's to complete; no announcement (saga {})", Masked.address(quiet.email()),
                            quiet.sagaId());
            case OpenOffboarding.Result.PurgedAtOnce clean ->
                    LOG.info("no content participants configured; portal instantly clean for {}",
                            Masked.address(clean.email()));
            case OpenOffboarding.Result.PurgeCommanded purge ->
                    LOG.info("commanding the content purge for {} (saga {}, requested by {})",
                            Masked.address(purge.email()), purge.sagaId(), purge.initiatedBy());
        }
    }

    private void onConfirmation(Envelope confirmation, String participant) {
        RecordPurgeConfirmation.Result recorded = runner.run(
                record,
                new RecordPurgeConfirmation.Input(
                        () -> valueOf(confirmation.requiredUuid(ClosureMessages.Field.USER_ID)),
                        () -> valueOf(confirmation.optionalUuid("sagaId")),
                        () -> participant));
        switch (recorded) {
            case RecordPurgeConfirmation.Result.Unplaceable unplaceable ->
                    LOG.warn("dropping a {} confirmation this service cannot place ({}): {}",
                            participant, unplaceable.refusals(), confirmation.summary());
            case RecordPurgeConfirmation.Result.AlreadyDecided late ->
                    LOG.info("{} marked user {} after the account's fate was known ({}); commanding what follows again",
                            participant, late.decided().userId(), late.decided().fate());
            case RecordPurgeConfirmation.Result.Stray stray ->
                    LOG.info("dropping stray {} purge confirmation for user {}: no saga is waiting for it",
                            participant, stray.userId());
            case RecordPurgeConfirmation.Result.StillWaiting waiting ->
                    LOG.info("recorded {} purge confirmation for user {}; saga not complete yet",
                            participant, waiting.userId());
            case RecordPurgeConfirmation.Result.Completed completed ->
                    LOG.info("all participants confirmed the mark for user {}; telling identity that the"
                            + " account may go", completed.userId());
        }
    }

    private void onAccountFate(Envelope word, AccountFate fate) {
        SettleContent.Result settled = runner.run(settle, new SettleContent.Input(
                () -> valueOf(word.requiredUuid(ClosureMessages.Field.CASE_ID)), fate));
        switch (settled) {
            case SettleContent.Result.Settled done ->
                    LOG.info("the account of user {} {}; its hidden content follows (saga {})",
                            done.decided().userId(), fate, done.decided().sagaId());
            case SettleContent.Result.NothingToSettle none ->
                    LOG.info("identity's word {} for saga {} settles nothing: decided before, or unknown",
                            fate, none.sagaId());
            case SettleContent.Result.Unplaceable unplaceable ->
                    LOG.warn("dropping identity's word {} that names no case ({}): {}",
                            fate, unplaceable.refusal(), word.summary());
        }
    }

    /** A field as a scenario takes it: its value, or every reason it could not be read. */
    private static <T> T valueOf(Envelope.Result<T> read) {
        if (!read.errors().isEmpty()) {
            throw new IllegalArgumentException(String.join(", ", read.errors()));
        }
        return read.value();
    }

    /** The participants know a person by this; a fact without it cannot be acted on. */
    private static UUID userIdOf(Envelope fact) {
        Envelope.Result<Optional<UUID>> read = fact.optionalUuid(ClosureMessages.Field.USER_ID);
        if (!read.errors().isEmpty() || read.value().isEmpty()) {
            throw new IllegalArgumentException(read.errors().toString());
        }
        return read.value().get();
    }

    /** The leaver's choices as they are stored, or none when they are over the cap. */
    private Optional<String> policyOf(Envelope fact) {
        Envelope.Result<Optional<JsonNode>> read = fact.objectWithin("policy", MAX_POLICY_BYTES);
        if (!read.warnings().isEmpty()) {
            LOG.warn("the policy on this deletion fact is over the {}-byte cap; starting the saga"
                            + " without it — the purge will use the participants' defaults ({})",
                    MAX_POLICY_BYTES, fact.summary());
        }
        return read.value().map(this::write);
    }

    private String write(JsonNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (Exception impossible) {
            throw new IllegalStateException("could not serialise event", impossible);
        }
    }
}
