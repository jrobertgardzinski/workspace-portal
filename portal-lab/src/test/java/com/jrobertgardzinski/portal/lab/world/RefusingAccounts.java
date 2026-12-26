package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The user rows, with the one fault the closure's second promise is about: an account that refuses
 * to go.
 *
 * <p>In production this is not an answer but an exception out of {@code deleteByEmail} inside the
 * transaction that deletes the account, so it is modelled the same way: once switched on, every
 * attempt throws, and stays thrown — a redelivery must not cure it. The kit's commit hooks cannot
 * stand in: they fire once, on whatever transaction the database opens next.
 *
 * <p>{@link FakeUserRepository} is final, hence a decorator; account-closure-2 has the same one,
 * unpublished. It counts the attempts, so a run can prove it reached the account at all.
 */
public final class RefusingAccounts implements UserRepository {

    private final FakeUserRepository rows;
    private boolean refusing;
    private int refusals;

    RefusingAccounts(FakeUserRepository rows) {
        this.rows = rows;
    }

    /** From now on the row stays, whatever asks it to go. */
    public void refuseDeletion() {
        refusing = true;
    }

    /** How many times something tried to delete an account and was refused. */
    public int refusals() {
        return refusals;
    }

    @Override
    public void deleteByEmail(Email email) {
        if (refusing) {
            refusals++;
            throw new AccountDeletionRefused(email);
        }
        rows.deleteByEmail(email);
    }

    /** The failure an account that refuses to go raises, so a run can tell it from any other. */
    public static final class AccountDeletionRefused extends IllegalStateException {
        AccountDeletionRefused(Email email) {
            super("the account of " + email.value() + " refuses to be deleted");
        }
    }

    @Override
    public Optional<User> findBy(Email email) {
        return rows.findBy(email);
    }

    @Override
    public List<User> findAllBy(Collection<UserId> ids) {
        return rows.findAllBy(ids);
    }

    @Override
    public void setRoles(Email email, Set<Role> roles) {
        rows.setRoles(email, roles);
    }

    @Override
    public int countAdmins() {
        return rows.countAdmins();
    }

    @Override
    public void updatePassword(Email email, HashedPassword passwordHash) {
        rows.updatePassword(email, passwordHash);
    }

    @Override
    public void updateEmail(Email currentEmail, Email newEmail) {
        rows.updateEmail(currentEmail, newEmail);
    }

    @Override
    public void markPendingDeletion(Email email) {
        rows.markPendingDeletion(email);
    }

    @Override
    public void clearPendingDeletion(Email email) {
        rows.clearPendingDeletion(email);
    }

    @Override
    public boolean isPendingDeletion(Email email) {
        return rows.isPendingDeletion(email);
    }

    @Override
    public boolean existsBy(NormalizedEmail normalizedEmail) {
        return rows.existsBy(normalizedEmail);
    }

    @Override
    public User save(User user) {
        return rows.save(user);
    }

    @Override
    public void startVerification(Email email, VerificationToken token) {
        rows.startVerification(email, token);
    }

    @Override
    public Optional<PendingVerification> completeVerification(VerificationToken token) {
        return rows.completeVerification(token);
    }

    @Override
    public void markVerified(Email email) {
        rows.markVerified(email);
    }

    @Override
    public boolean isVerified(Email email) {
        return rows.isVerified(email);
    }

    @Override
    public boolean isPasswordless(Email email) {
        return rows.isPasswordless(email);
    }

    @Override
    public void setPasswordless(Email email, boolean passwordless) {
        rows.setPasswordless(email, passwordless);
    }

    @Override
    public Optional<Email> findEmailByFederatedIdentity(String provider, String subject) {
        return rows.findEmailByFederatedIdentity(provider, subject);
    }

    @Override
    public void linkFederatedIdentity(String provider, String subject, Email userEmail) {
        rows.linkFederatedIdentity(provider, subject, userEmail);
    }
}
