package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.identity.UserId;

/** What the memes, the comments and the saved items have in common: each step is a transaction in their own process. */
abstract class ContentService {
    final Process process;

    ContentService(Process process) {
        this.process = process;
    }

    void hide(UserId leaver) {
        process.inTransaction(() -> hiding(leaver));
    }

    void restore(UserId leaver) {
        process.inTransaction(() -> restoring(leaver));
    }

    void destroyHidden(UserId leaver) {
        process.inTransaction(() -> destroying(leaver));
    }

    void delete(UserId leaver) {
        process.inTransaction(() -> {
            hiding(leaver); // the use cases destroy only what was hidden first
            destroying(leaver);
        });
    }

    abstract void post(UserId author);

    abstract boolean hasVisible(UserId author);

    abstract boolean hasHidden(UserId author);

    abstract void hiding(UserId leaver);

    abstract void restoring(UserId leaver);

    abstract void destroying(UserId leaver);
}
