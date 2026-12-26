package com.jrobertgardzinski.offboarding.usecase;

import com.jrobertgardzinski.offboarding.domain.Decided;

import java.util.Set;
import java.util.UUID;

/**
 * Everything the saga says to the world outside this service, in the saga's own words: three
 * commands to the participants that hold the leaver's content, and the one verdict identity is
 * waiting for. No topic, no JSON and no key here — which wire carries a sentence and how it is
 * spelt there is the adapter's business; that it is SAID, and when, is the saga's.
 *
 * <p>Every call is made INSIDE the transaction of the scenario that decided it, and every one of
 * them must be DURABLE and share that transaction's fate: a command that outlived a rollback would
 * have the participants act on a case that never moved, and a verdict lost after the commit would
 * leave identity waiting for an answer the saga already gave. How that is achieved (an outbox, in
 * production) is the adapter's business too.
 *
 * <p>It used to be achieved by hand. Until 2026-11-28 the scenarios only answered, the router
 * turned the answers into messages, and the Kafka loop sent them after the commit, marked the
 * saga announced once the broker had them, charged a retry once its re-command had landed, and
 * left the sweeper to find and re-send whatever had not. That was a promise kept in the transport,
 * where nothing that runs the saga without Kafka — the estate's simulation above all — could see
 * it, so the simulation had to copy it. Here it is a port, and the transaction is the promise.
 */
public interface SagaAnnouncer {

    /**
     * The participants are to MARK the leaver's content: take it out of every public read, destroy
     * nothing. Said when a case opens, and again by the sweeper when a participant stayed silent —
     * the re-command repeats the original, the leaver's stored choices included.
     *
     * @param policy      the leaver's choices as stored, an opaque JSON object, or null
     * @param initiatedBy who asked for the closure, in the closure's own word, or null (read as SELF)
     */
    void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy);

    /**
     * The participants are to ERASE what they marked — the closure, said once identity has deleted
     * the account, so once the case can no longer fail. It carries the leaver's
     * choices because the participants apply their rule at erasure time.
     */
    void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy);

    /**
     * The participants are to RESTORE what they marked — the compensation, said when the case is
     * given up on or the account stays. To every participant, not only to the ones that confirmed: a mark whose
     * confirmation was lost is still a mark. Putting content back applies no rule, so it carries
     * no choices.
     */
    void commandRestore(UUID sagaId, UUID userId);

    /**
     * The participants hear what follows from the account's fate: ERASE when it is gone, RESTORE
     * when it stays.
     */
    default void commandWhatFollows(Decided decided) {
        switch (decided.fate()) {
            case GONE -> commandErase(decided.sagaId(), decided.userId(), decided.policy(), decided.initiatedBy());
            case STAYS -> commandRestore(decided.sagaId(), decided.userId());
        }
    }

    /**
     * Identity is told that everything is hidden, so the account may go: {@code PORTAL_CONTENT_PURGED}.
     * Its answer decides whether the content is destroyed or given back.
     *
     * @param userId         the leaver the verdict is about, by identity — null for a saga opened
     *                       before the id travelled with the fact
     * @param email          the account, by the address identity knows it under
     * @param securitySagaId identity's own handle on the deletion, echoed back so it settles THE
     *                       deletion the verdict is about; null when the fact carried none
     */
    void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId);

    /**
     * Identity is told the portal gave up: {@code PORTAL_PURGE_FAILED}, naming the participants
     * that DID mark before the failure — a partial purge is worth knowing about.
     */
    void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                             Set<String> confirmed);

    /**
     * Whether a MARK this case said is committed and still waiting to leave: written, and not yet
     * handed to the wire. The one question the port answers rather than says, because only the
     * adapter knows where its words wait.
     *
     * <p>The sweeper asks it before it judges an overdue case ({@code SagaStore#sweepOverdue}). An
     * outbox does not promise to send in the order it was written: a mark a dead process left
     * behind goes out whenever the relay comes round, and a compensation written after it may
     * leave first. A case given up on in that window had its content restored and then hidden
     * again, after identity was told the portal failed. Until 2026-11-28 the transport kept this
     * promise by charging a retry only once the broker had the re-command; this is the same
     * promise, asked of whoever holds the words now.
     *
     * @param userId the leaver, or null for a case opened before the id travelled with the fact
     */
    boolean markStillWaiting(UUID sagaId, UUID userId);
}
