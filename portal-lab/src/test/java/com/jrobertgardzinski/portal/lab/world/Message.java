package com.jrobertgardzinski.portal.lab.world;

import java.util.List;

/**
 * What the parts say to each other, as records instead of JSON: the boundary bans Jackson, and a
 * record says the same thing. Fields are written as the wire carries them — text, with null for a
 * field the record does not have — so the glue that reads them has the same choices to make as
 * the production adapters, and a test can compare the two on the same inputs.
 *
 * <p>The one thing a record cannot say is a field present as JSON null, or a value of the wrong
 * JSON type; the comparison with the router leaves those cases out and says so.
 */
public sealed interface Message {

    /**
     * Identity's fact that a closure began ({@code ACCOUNT_DELETION_REQUESTED}), on
     * security-events, keyed by the address — as {@code OutboxClosureAnnouncer} writes it.
     *
     * @param id          the fact's own id: a new one for every announcement
     * @param sagaId      identity's saga, which the verdict is addressed back to
     * @param userId      the leaver as the content parts know them
     * @param initiatedBy who asked, in its wire form
     * @param policy      an administrator's conditions, opaque JSON; none in the pilot
     */
    record AccountDeletionRequested(String id, String sagaId, String email, String userId,
                                    String initiatedBy, String policy) implements Message {
    }

    /**
     * Offboarding's command to every participant ({@code PURGE_USER_CONTENT}, {@code
     * ERASE_USER_CONTENT}, {@code RESTORE_USER_CONTENT}), on content-commands, keyed by the leaver.
     */
    record Command(String type, String sagaId, String userId, String initiatedBy, String policy)
            implements Message {
    }

    /** A participant's word that it hid the leaver's share ({@code USER_CONTENT_PURGED}). */
    record Confirmation(String sagaId, String userId, int reserved) implements Message {
    }

    /**
     * Offboarding's verdict to identity ({@code PORTAL_CONTENT_PURGED} or {@code
     * PORTAL_PURGE_FAILED}), on offboarding-events, keyed by the leaver.
     *
     * @param id        derived from the case and the verdict, so a repetition is the same message
     * @param sagaId    identity's saga, as the fact gave it; null when it gave none
     * @param confirmed the participants that had hidden their share, sorted; only on a failure
     */
    record Verdict(String id, String type, String email, String sagaId, List<String> confirmed)
            implements Message {
    }

    /** Identity's mail to a leaver whose account is gone. */
    record Goodbye(String email) implements Message {
    }

    /** Identity's mail to a leaver whose closure was given up. */
    record Apology(String email) implements Message {
    }

    /** Memes: a meme is gone, so whatever points at it can go too ({@code MEME_DELETED}). */
    record MemeDeleted(String memeId) implements Message {
    }

    /** Comments: these comments under a meme are gone ({@code COMMENTS_DELETED}). */
    record CommentsDeleted(String memeId, List<String> commentIds) implements Message {
    }

    /**
     * Design B′, offboarding to identity: every part has hidden the leaver's share and nothing is
     * destroyed yet. Not in {@code ClosureMessages}: B′ is the lab's, and this is one of its new
     * sentences (plan §5). The id is derived from the case, so a re-announcement is the same message.
     */
    record ContentHidden(String id, String caseId, String email, String securitySagaId, String userId)
            implements Message {
    }

    /** Design B′, identity to offboarding: the account is gone, so the content may go too. */
    record AccountGone(String caseId, String userId) implements Message {
    }

    /** Design B′, identity to offboarding: the account stayed, so everything hidden comes back. */
    record AccountStays(String caseId, String userId) implements Message {
    }

    /** Not a production message: a minute passes, and the jobs that run on a schedule run. */
    record Tick() implements Message {
    }
}
