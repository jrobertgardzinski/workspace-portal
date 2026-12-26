package com.jrobertgardzinski.portal.lab.world;

/**
 * The parts of the portal an arrangement places in databases: one per bounded context the closure
 * of an account touches. {@code Architecture.everyArrangement} takes these names; a part's rows live in
 * the database its arrangement gives it.
 */
public final class Parts {

    public static final String IDENTITY = "identity";
    /** Today's coordinator of the closure saga: design B's, and nobody else's. */
    public static final String OFFBOARDING = "offboarding";
    public static final String MEMES = "memes";
    public static final String COMMENTS = "comments";
    public static final String COLLECTIONS = "collections";

    private Parts() {
    }
}
