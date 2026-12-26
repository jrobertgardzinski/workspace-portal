package com.jrobertgardzinski.comments.domain;

import java.util.List;

/**
 * The outbound edge of the deletion CHOREOGRAPHY: what this service tells the rest of the portal
 * after a comment, or a whole thread, is gone. One implementation talks to the broker, one says
 * nothing (for tests and broker-less dev runs); both live in infrastructure, as adapters of this
 * port do.
 *
 * <p>It was an infrastructure interface until the cascade became a protocol, on the grounds that
 * no use case calls it — true, and beside the point: it is the hop's outbound edge, and while it
 * was declared in infrastructure no application-level test could drive the hop end to end. That
 * is the same leak RequestedBy was in offboarding before 2026-09-12. Whoever owns the transaction
 * of a deletion calls it: the participants of the two cross-service processes, and the scenario
 * that deletes a single comment.
 *
 * <p>The implementation writes an outbox row, so the call belongs INSIDE the deletion's unit of work
 * rather than after it: the announcement shares the fate of the delete in both directions.
 */
public interface CommentEvents {

    /**
     * Announce that comments under one meme are gone, naming every one that went.
     *
     * @param memeId     the meme they hung under — also the event's partition key
     * @param commentIds the deleted comments, never empty (an empty announcement carries no fact)
     */
    void commentsDeleted(String memeId, List<String> commentIds);
}
