package com.jrobertgardzinski.portal.lab.world;

/**
 * Everything of alice's the laws look at, read between transactions. Counts, not ids: the ids of
 * users are random, and nothing random may reach the outcomes file.
 *
 * @param accountExists   her row in the user repository
 * @param accountLocked   the row is marked pending deletion, so she cannot sign in
 * @param sessions        active sessions
 * @param factors         enrolled second factors
 * @param recoveryCodes   unused recovery codes
 * @param mailedLink      a password-reset link she was mailed is still pending
 * @param stepUp          the step-up she earned before asking is still unspent
 * @param memesVisible    her memes in the gallery
 * @param memesHidden     her memes held but out of sight
 * @param commentsVisible her comments in their threads
 * @param commentsHidden  her comments held but out of sight
 * @param referencesVisible her saved references in her list
 * @param referencesHidden  her saved references held but out of sight
 * @param ballots         her ballots on memes and comments
 * @param messages        messages the parts handed to the broker
 */
public record Snapshot(
        boolean accountExists,
        boolean accountLocked,
        int sessions,
        int factors,
        int recoveryCodes,
        boolean mailedLink,
        boolean stepUp,
        int memesVisible,
        int memesHidden,
        int commentsVisible,
        int commentsHidden,
        int referencesVisible,
        int referencesHidden,
        int ballots,
        int messages) {

    public int memesHeld() {
        return memesVisible + memesHidden;
    }

    public int commentsHeld() {
        return commentsVisible + commentsHidden;
    }

    public int referencesHeld() {
        return referencesVisible + referencesHidden;
    }
}
