package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;

import java.util.Optional;
import java.util.UUID;

/**
 * What identity says about a closure, into an outbox in identity's database: what it says leaves
 * only if the transaction that said it commits. No test-jar publishes a ClosureAnnouncer, so the
 * lab writes this one; the production adapter is an outbox too.
 */
final class ClosureAnnouncerOnOutbox implements ClosureAnnouncer {

    private final InMemoryOutbox<Message> outbox;

    ClosureAnnouncerOnOutbox(InMemoryOutbox<Message> outbox) {
        this.outbox = outbox;
    }

    @Override
    public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
        outbox.append(new Message.ClosureAnnounced(closure.target().value(), sagaId));
    }

    @Override
    public void goodbye(Email to) {
        outbox.append(new Message.Goodbye(to.value()));
    }

    @Override
    public void apology(Email to) {
        outbox.append(new Message.Apology(to.value()));
    }
}
