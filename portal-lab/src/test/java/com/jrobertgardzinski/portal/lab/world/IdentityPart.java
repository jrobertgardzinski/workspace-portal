package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.orchestration.account.CompensateOverduePurges;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.usecase.account.CloseAccount;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.security.usecase.account.FakeAccountDeletionSagaRepository;
import com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Security's share of a closure: the account, what hangs on it (sessions, second factor, recovery
 * codes, mailed links, a step-up), and the real use cases that close and delete it — every fake on
 * the database the arrangement gives identity, so a rollback takes all of it back.
 *
 * <p>The design under test enters through {@link #startAccountDeletion(ContentPurge)}: the product's
 * own scenario, with the design as its ContentPurge.
 */
public final class IdentityPart {

    private static final SessionTokensConfig SESSIONS = new SessionTokensConfig(
            new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1));

    private final FakeTransactions database;
    private final OrchestrationRunner runner;
    private final Clock clock;
    private final FakeUserRepository users;
    private final RefusingAccounts accounts;
    private final FakeSessionRepository sessions;
    private final FakeEnrolledFactorRepository factors;
    private final FakeMailedLinkRepository mailedLinks;
    private final FakeAccountDeletionSagaRepository sagas;
    private final TableElevations elevations;
    private final ClosureAnnouncerOnOutbox announcer;
    private final DeleteAccount deleteAccount;
    private Duration givesUpAfter = Duration.ofMinutes(12);

    IdentityPart(FakeTransactions database, OrchestrationRunner runner, Clock clock, Broker<Wire.Post> topics) {
        this.database = database;
        this.runner = runner;
        this.clock = clock;
        this.users = new FakeUserRepository(database, clock);
        this.accounts = new RefusingAccounts(users);
        this.sessions = new FakeSessionRepository(database, clock);
        this.factors = new FakeEnrolledFactorRepository(database);
        this.mailedLinks = new FakeMailedLinkRepository(database, clock);
        this.sagas = new FakeAccountDeletionSagaRepository(database);
        this.elevations = new TableElevations(database);
        this.announcer = new ClosureAnnouncerOnOutbox(new InMemoryOutbox<>(database, topics));
        this.deleteAccount = new DeleteAccount(accounts, sessions, factors, mailedLinks);
    }

    /**
     * The product's own branch of beginning a deletion: with {@code awaitPortalPurge} false it
     * deletes the account and says goodbye in the caller's transaction; with it true it records a
     * saga and announces the closure.
     */
    public BeginAccountDeletion beginAccountDeletion(boolean awaitPortalPurge) {
        return new BeginAccountDeletion(sagas, announcer, deleteAccount, accounts,
                new AccountDeletionConfig(givesUpAfter, awaitPortalPurge), clock);
    }

    /**
     * How long security waits for the portal before it gives the account back: twelve minutes, a
     * property that can be overridden — nothing but a test that copies offboarding's number ties it
     * to offboarding's own clock.
     */
    public void givesUpAfter(Duration timeout) {
        this.givesUpAfter = timeout;
    }

    /** Security's scheduled job: every deletion the portal has not answered in time is given up. */
    public CompensateOverduePurges compensateOverduePurges() {
        return new CompensateOverduePurges(sagas, accounts, announcer,
                new AccountDeletionConfig(givesUpAfter, true), clock);
    }

    /** Security's answer to offboarding's PURGED: delete the account and say goodbye. */
    public CompletePurge completePurge() {
        return new CompletePurge(sagas, deleteAccount, announcer, clock);
    }

    /** Security's answer to offboarding's FAILED: unlock the account and apologise. */
    public CompensatePurge compensatePurge() {
        return new CompensatePurge(sagas, accounts, announcer, clock);
    }

    StartAccountDeletion startAccountDeletion(ContentPurge design) {
        CloseAccount closeAccount = new CloseAccount(accounts, sessions, design);
        RequireRole requireRole = new RequireRole(BootstrapAdmins.none(), email -> Set.of());
        return new StartAccountDeletion(accounts, closeAccount, requireRole, elevations);
    }

    UserId register(Email email) {
        User user = users.save(new User(email, new HashedPassword("argon2:" + email.value())));
        sessions.store(SessionTokens.createFor(email, SESSIONS, clock, AccessTokenMintPort.RANDOM));
        factors.enrol(new EnrolledFactor(email, FactorType.TOTP, "authenticator app", 0, "a-secret"));
        factors.replaceRecoveryCodes(email, List.of("hash-of-code-1", "hash-of-code-2"));
        mailedLinks.startReset(email, PasswordResetToken.random());
        return user.id();
    }

    AccessToken steppedUp(StepUpAction action) {
        AccessToken token = AccessToken.random();
        elevations.elevate(token.value(), action);
        return token;
    }

    boolean holdsStepUp(AccessToken token, StepUpAction action) {
        return elevations.holds(token.value(), action);
    }

    void dropStepUp(AccessToken token, StepUpAction action) {
        elevations.consume(token.value(), action);
    }

    public OrchestrationRunner runner() {
        return runner;
    }

    public FakeTransactions database() {
        return database;
    }

    /** The product's deletion of an account and what hangs on it. */
    public DeleteAccount deleteAccount() {
        return deleteAccount;
    }

    /** Security's goodbye and apology, through its outbox. */
    public ClosureAnnouncer closureAnnouncer() {
        return announcer;
    }

    /** Security's own record of the deletions it began. */
    public FakeAccountDeletionSagaRepository deletions() {
        return sagas;
    }

    public RefusingAccounts accounts() {
        return accounts;
    }

    FakeSessionRepository sessions() {
        return sessions;
    }

    FakeEnrolledFactorRepository factors() {
        return factors;
    }

    FakeMailedLinkRepository mailedLinks() {
        return mailedLinks;
    }
}
