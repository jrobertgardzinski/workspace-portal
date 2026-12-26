package com.jrobertgardzinski.offboarding.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * What each of the saga's sentences IS on the wire — the {@code PURGE_USER_CONTENT} command,
 * byte-compatible with the one security's orchestrator used to emit, so the participants never
 * noticed the changing of the guard; the closure and the compensation in the same envelope; and the
 * single outcome security waits for, {@code PORTAL_CONTENT_PURGED} or {@code PORTAL_PURGE_FAILED}.
 * The pacts in this module pin every byte of it.
 *
 * <p>One method per sentence of the {@code SagaAnnouncer} port in offboarding-usecase, with the same
 * arguments, so every adapter of that port — the outbox in production, the simulation in
 * portal-specs, the recorder the tests read — spells the saga the same way: through this class.
 * It lives here and not in infrastructure because this is the layer that owns the conversation,
 * and the contract tests that hold the conversation to its neighbours' pacts live beside it. It
 * cannot implement the port itself, and that is on purpose: this module sees the use cases only in
 * its tests, so that the router cannot call one past the runner and its transaction.
 *
 * <p>Until 2026-11-28 this was the second half of {@code EventsRouter}, which turned each scenario's
 * answer into messages for the Kafka loop to send after the commit.
 */
public final class SagaMessages {

    /**
     * The three commands this orchestrator sends its participants, and the whole reason the saga
     * has a compensation worth the name.
     *
     * <p>{@link #MARK_COMMAND} is unchanged on the wire (the participants' pacts pin it) but no
     * longer means "destroy": a participant marks the leaver's content, which takes it out of every
     * public read and destroys nothing. Its confirmation — also unchanged — therefore now means
     * "reserved", and a reservation is a thing that can be given back.
     *
     * <p>{@link #ERASE_COMMAND} is the CLOSURE: sent once every required participant has confirmed,
     * so once the case can no longer fail. It is what actually deletes, and past it the saga has
     * nothing left but retrying.
     *
     * <p>{@link #RESTORE_COMMAND} is the compensation: sent when the case is given up on, so the
     * marks come off and the content is public again. It goes to EVERY participant, not only to the
     * ones that confirmed — a participant may have marked and had its confirmation lost, and
     * restoring what was never marked is a no-op by construction.
     */
    // the names themselves live in account-closure, where identity and the participants read the
    // same ones; these stay as this class's own vocabulary so the code below still reads as a saga
    public static final String MARK_COMMAND = ClosureMessages.PURGE_USER_CONTENT;
    public static final String ERASE_COMMAND = ClosureMessages.ERASE_USER_CONTENT;
    public static final String RESTORE_COMMAND = ClosureMessages.RESTORE_USER_CONTENT;

    private static final Logger LOG = LoggerFactory.getLogger(SagaMessages.class);

    private final ObjectMapper mapper;

    public SagaMessages(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * The mark — the first command of a case, and the sweeper's re-command of it, which is the SAME
     * message, the leaver's choices restored verbatim from the saga included: a re-commanded purge
     * must not silently fall back to the participants' defaults.
     */
    public SagaMessage mark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        return command(MARK_COMMAND, sagaId, userId, policy, initiatedBy);
    }

    /**
     * The closure carries the leaver's stored policy: the participants apply their rule (delete,
     * anonymise, keep the popular ones) at ERASURE time, not at mark time, because the rule reads
     * vote scores and the leaver's own votes only go with the erasure.
     */
    public SagaMessage erase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        return command(ERASE_COMMAND, sagaId, userId, policy, initiatedBy);
    }

    /**
     * The compensation carries no policy and no basis: putting content back applies no rule, so
     * neither field has anything to decide here (the payload states SELF, the safe reading of null).
     */
    public SagaMessage restore(UUID sagaId, UUID userId) {
        return command(RESTORE_COMMAND, sagaId, userId, null, null);
    }

    public SagaMessage purged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
        return outcome(ClosureMessages.PORTAL_CONTENT_PURGED, sagaId, userId, email, securitySagaId,
                null);
    }

    public SagaMessage purgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                   Set<String> confirmed) {
        return outcome(ClosureMessages.PORTAL_PURGE_FAILED, sagaId, userId, email, securitySagaId,
                confirmed);
    }

    /**
     * The three commands, in ONE envelope — same topic, same key, same fields, only the
     * {@code type} differs, so a participant routes all three from one listener and an operator
     * reading the topic sees one conversation.
     *
     * <p>The id is fresh per command: two commands of one case are two distinct messages, and a
     * redelivery of either repeats its own id, which is what an outbox keyed by it guarantees.
     */
    private SagaMessage command(String type, UUID sagaId, UUID userId, String storedPolicy,
                                String initiatedBy) {
        String id = UUID.randomUUID().toString();
        JsonNode policy = storedPolicy(sagaId, storedPolicy);
        ObjectNode command = mapper.createObjectNode()
                .put("id", id)
                .put("sagaId", sagaId.toString())
                .put("type", type)
                // the basis, on ALL THREE commands and not only on the one that applies a rule:
                // one envelope, so a participant routes them from a single listener and an
                // operator reading the topic sees one conversation. Null for a saga opened before
                // the column existed, which the participants read exactly as SELF
                .put(ClosureMessages.Field.INITIATED_BY,
                        initiatedBy == null ? ClosureInitiator.SELF.wire() : initiatedBy)
                // envelope version (workspace ADR 0004): fields only ever added within version 1
                .put("version", 1);
        if (userId != null) {
            // the leaver, by identity — the only key a command carries; a saga opened before the
            // cutover has none, and the participants drop such a command as addressed to nobody
            command.put(ClosureMessages.Field.USER_ID, userId.toString());
        }
        if (policy != null && policy.isObject()) {
            command.set("policy", policy);   // the leaver's choices, ferried untouched
        }
        return new SagaMessage(id, type, sagaId, Destination.PARTICIPANTS, keyOf(sagaId, userId),
                write(command));
    }

    /**
     * The partition key of everything the saga says: the leaver, by identity, so one person's
     * messages stay ordered. A saga opened before the cutover knows no leaver, and its messages are
     * keyed by the case instead — its commands used to go out under an EMPTY key, which an outbox
     * refuses (a row without a key is a row nobody can partition), and one case's messages still
     * share a partition either way.
     *
     * <p>The verdict was keyed by the leaver's ADDRESS until 2026-11-28. The key is not only a
     * partition: the outbox stores it in a column and names it in every line it logs about a send
     * that failed, and this service keeps addresses out of its logs ({@code Masked}) because a log
     * has no retention anybody controls. The id keeps one person's verdicts on one partition, as
     * the address did, without the address.
     */
    public static String keyOf(UUID sagaId, UUID userId) {
        return userId == null ? sagaId.toString() : userId.toString();
    }

    /**
     * The single verdict security waits for. {@code securitySagaId} is SECURITY's handle, echoed
     * from the fact that opened this case (null for a saga that never got one) — the correlation
     * that lets security settle THE deletion this verdict is about instead of matching by email
     * address, where a late verdict of a closed case compensates a newer request for the same
     * person. The field is spelled {@code sagaId} on the wire, exactly as on the fact: on this
     * boundary that name means "the saga in SECURITY's terms", while on the participants'
     * boundary (the purge command and its confirmation) it means the portal's own. Additive within
     * envelope version 1 (workspace ADR 0004).
     */
    private SagaMessage outcome(String type, UUID sagaId, UUID userId, String email,
                                UUID securitySagaId, Set<String> confirmed) {
        // the id is DERIVED from (saga, type), never random: a case reaches each verdict once (the
        // once-latches see to that), and anything that ever has to say it again — a redelivery
        // above all — must say it byte for byte, so consumers deduplicate on the id
        String id = UUID.nameUUIDFromBytes((sagaId + "|" + type).getBytes(StandardCharsets.UTF_8))
                .toString();
        ObjectNode node = mapper.createObjectNode()
                .put("id", id)
                .put("type", type)
                .put("email", email)
                .put("version", 1);
        // this service's own handle on the case: identity echoes it when it says what became of the account
        node.put(ClosureMessages.Field.CASE_ID, sagaId.toString());
        if (securitySagaId != null) {
            node.put("sagaId", securitySagaId.toString());
        }
        if (confirmed != null) {
            // the partial-purge disclosure: which participants DID purge before the failure —
            // sorted, keeping every rendering of the same outcome byte-identical here too
            ArrayNode names = node.putArray("confirmed");
            new TreeSet<>(confirmed).forEach(names::add);
        }
        return new SagaMessage(id, type, sagaId, Destination.SECURITY, keyOf(sagaId, userId),
                write(node));
    }

    /** The stored policy back into the node a command ferries; null stays null. */
    private JsonNode storedPolicy(UUID sagaId, String storedPolicy) {
        if (storedPolicy == null) {
            return null;
        }
        try {
            return mapper.readTree(storedPolicy);
        } catch (Exception unreadable) {
            // stored by us off a parsed fact, so this cannot really happen — but a re-command
            // with the participants' defaults still beats a wedged sweeper pass
            LOG.warn("stored policy for saga {} is unreadable; re-commanding without it", sagaId);
            return null;
        }
    }

    private String write(JsonNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (Exception impossible) {
            throw new IllegalStateException("could not serialise event", impossible);
        }
    }
}
