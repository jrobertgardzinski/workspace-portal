package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

/**
 * What identity says about a closure, into an outbox in identity's database, so it leaves only if
 * the transaction that said it commits. No test-jar publishes a ClosureAnnouncer; this one says
 * what {@code OutboxClosureAnnouncer} says, as records: a fact with a NEW id on every
 * announcement, keyed by the address, and the two mails.
 */
final class ClosureAnnouncerOnOutbox implements ClosureAnnouncer {

    private final InMemoryOutbox<Wire.Post> outbox;
    private int facts;

    ClosureAnnouncerOnOutbox(InMemoryOutbox<Wire.Post> outbox) {
        this.outbox = outbox;
    }

    @Override
    public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
        if (!closure.choices().rules().isEmpty()) {
            throw new UnsupportedOperationException(
                    "a closure with conditions travels as JSON, which the lab's boundary bans (plan §5)");
        }
        String email = closure.target().value();
        outbox.append(new Wire.Post(Wire.SECURITY_EVENTS, email, new Message.AccountDeletionRequested(
                newFactId(email), sagaId.toString(), email, leaver.map(UserId::toString).orElse(null),
                closure.requestedBy().wire(), null)));
    }

    @Override
    public void goodbye(Email to) {
        outbox.append(new Wire.Post(Wire.MAIL, to.value(), new Message.Goodbye(to.value())));
    }

    @Override
    public void apology(Email to) {
        outbox.append(new Wire.Post(Wire.MAIL, to.value(), new Message.Apology(to.value())));
    }

    /** New for every announcement, as production's random one, but the same in every run of a seed. */
    private String newFactId(String email) {
        facts++;
        return UUID.nameUUIDFromBytes(("fact " + facts + " of " + email).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
