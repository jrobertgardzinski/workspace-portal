package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.AccountDeletionRequested;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.ContentPurged;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.CloseAccount;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.FakeAccountDeletionSagaRepository;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The accounts BC: the real use cases on fake ports. The account goes at once, together with the
 * content, or it is requested first and goes when the saga says that the content is gone.
 */
public class Accounts {
    public final Process process;
    private final FakeUserRepository users;
    private final CloseAccount closeWithContent;
    private final CloseAccount closeWithSaga;
    private final DeleteAccount deleteAccount;
    private final CompletePurge completePurge;
    private boolean deletionBreaks;

    public Accounts(Process process, Consumer<UserId> deleteContentOf, Consumer<Object> publish) {
        this.process = process;
        this.users = new FakeUserRepository(process.database, Clock.systemUTC());
        var sessions = new FakeSessionRepository(process.database, Clock.systemUTC());
        this.deleteAccount = new DeleteAccount(users, sessions, new FakeEnrolledFactorRepository(process.database),
                new FakeMailedLinkRepository(process.database, Clock.systemUTC()));
        this.closeWithContent = new CloseAccount(users, sessions,
                closure -> deleteContentOf.accept(idOf(closure.target())));

        var sagas = new FakeAccountDeletionSagaRepository(process.database);
        var announcer = new PublishingAnnouncer(publish);
        var beginDeletion = new BeginAccountDeletion(sagas, announcer, deleteAccount, users,
                new AccountDeletionConfig(Duration.ofMinutes(12), true), Clock.systemUTC());
        this.closeWithSaga = new CloseAccount(users, sessions, beginDeletion::execute);
        this.completePurge = new CompletePurge(sagas, deleteAccount, announcer, Clock.systemUTC());
    }

    /** From now on every transaction that deletes an account breaks just before its commit. */
    public void breakDeletion() {
        deletionBreaks = true;
    }

    public void delete(Email email) {
        breakIfAsked();
        process.inTransaction(() -> {
            closeWithContent.execute(AccountClosure.requestedByOwner(email));
            deleteAccount.execute(email);
        });
    }

    public void requestDeletion(Email email) {
        process.inTransaction(() -> closeWithSaga.execute(AccountClosure.requestedByOwner(email)));
    }

    public void on(ContentPurged purged) {
        breakIfAsked();
        new OrchestrationRunner(process.database).run(completePurge,
                new CompletePurge.Input(Optional.of(purged.accountsSagaId()), () -> Email.of(purged.email())));
    }

    private void breakIfAsked() {
        if (deletionBreaks) {
            process.database.failBeforeCommit();
        }
    }

    public UserId register(Email email) {
        return users.save(new User(email, new HashedPassword("hash"))).id();
    }

    public boolean exists(Email email) {
        return users.findBy(email).isPresent();
    }

    public UserId idOf(Email email) {
        return users.findBy(email).orElseThrow().id();
    }

    private record PublishingAnnouncer(Consumer<Object> publish) implements ClosureAnnouncer {

        @Override
        public void announce(AccountClosure closure, UUID sagaId, Optional<UserId> leaver) {
            publish.accept(new AccountDeletionRequested(sagaId, leaver.orElseThrow(), closure.target().value()));
        }

        @Override
        public void goodbye(Email to) {
        }

        @Override
        public void apology(Email to) {
        }
    }
}
