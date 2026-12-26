package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;

import java.util.Optional;
import java.util.UUID;

/** What the memes, the comments and the saved items have in common: a part in the deletion of an account. */
public abstract class ContentService {
    public final Process process;

    public ContentService(Process process) {
        this.process = process;
    }

    /** Hide, destroy or restore the leaver's content. Production's own class carries it out. */
    public abstract void on(ClosureCommand command);

    /** Without a saga: the same two commands at once, in one transaction. */
    public void delete(UserId leaver) {
        UUID noSaga = UUID.randomUUID();
        process.inTransaction(() -> {
            on(command(ClosureMessages.PURGE_USER_CONTENT, noSaga, leaver));
            on(command(ClosureMessages.ERASE_USER_CONTENT, noSaga, leaver));
        });
    }

    public static ClosureCommand command(String type, UUID sagaId, UserId leaver) {
        return new ClosureCommand(type, sagaId.toString(), leaver, ClosureInitiator.SELF.wire(), Optional.empty());
    }

    public abstract void post(UserId author);

    public abstract boolean hasVisible(UserId author);

    public abstract boolean hasHidden(UserId author);
}
