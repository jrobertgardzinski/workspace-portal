package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.identity.UserId;

/** What the memes, the comments and the saved items have in common: each step is a transaction in their own process. */
public abstract class ContentService {
    public final Process process;

    public ContentService(Process process) {
        this.process = process;
    }

    public void hide(UserId leaver) {
        process.inTransaction(() -> hiding(leaver));
    }

    public void restore(UserId leaver) {
        process.inTransaction(() -> restoring(leaver));
    }

    public void destroyHidden(UserId leaver) {
        process.inTransaction(() -> destroying(leaver));
    }

    public void delete(UserId leaver) {
        process.inTransaction(() -> {
            hiding(leaver); // the use cases destroy only what was hidden first
            destroying(leaver);
        });
    }

    public abstract void post(UserId author);

    public abstract boolean hasVisible(UserId author);

    public abstract boolean hasHidden(UserId author);

    protected abstract void hiding(UserId leaver);

    protected abstract void restoring(UserId leaver);

    protected abstract void destroying(UserId leaver);
}
