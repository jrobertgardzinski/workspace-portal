package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.CloseAccount;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;

import java.time.Clock;
import java.util.function.Consumer;

/** The accounts BC: the real use cases on fake ports. It knows the content only through ContentPurge. */
public class Accounts {
    public final Process process;
    private final FakeUserRepository users;
    private final CloseAccount closeAccount;
    private final DeleteAccount deleteAccount;

    public Accounts(Process process, Consumer<UserId> purgeContentOf) {
        this.process = process;
        this.users = new FakeUserRepository(process.database, Clock.systemUTC());
        var sessions = new FakeSessionRepository(process.database, Clock.systemUTC());
        ContentPurge contentPurge = closure -> purgeContentOf.accept(idOf(closure.target()));
        this.closeAccount = new CloseAccount(users, sessions, contentPurge);
        this.deleteAccount = new DeleteAccount(users, sessions, new FakeEnrolledFactorRepository(process.database),
                new FakeMailedLinkRepository(process.database, Clock.systemUTC()));
    }

    public void delete(Email email) {
        process.inTransaction(() -> {
            closeAccount.execute(AccountClosure.requestedByOwner(email)); // locks the account and calls ContentPurge
            deleteAccount.execute(email);
        });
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
}
