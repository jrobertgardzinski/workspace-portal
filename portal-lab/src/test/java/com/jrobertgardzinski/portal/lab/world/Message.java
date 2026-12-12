package com.jrobertgardzinski.portal.lab.world;

import java.util.List;
import java.util.UUID;

/**
 * What a part says to the others, as the lab hands it to a broker: typed records, one per port
 * method, so nothing here parses JSON. A message leaves through a part's outbox, so it reaches the
 * broker only when the transaction that said it commits.
 */
public sealed interface Message {

    /** Identity asks the portal to get rid of a leaver's content (ClosureAnnouncer.announce). */
    record ClosureAnnounced(String email, UUID sagaId) implements Message {
    }

    /** Identity's mail to a leaver whose account is gone (ClosureAnnouncer.goodbye). */
    record Goodbye(String email) implements Message {
    }

    /** Identity's mail to a leaver whose closure was given up (ClosureAnnouncer.apology). */
    record Apology(String email) implements Message {
    }

    /** Memes: a meme is gone, so whatever points at it can go too (MemeEvents). */
    record MemeDeleted(String memeId) implements Message {
    }

    /** Comments: these comments under a meme are gone (CommentEvents). */
    record CommentsDeleted(String memeId, List<String> commentIds) implements Message {
    }
}
