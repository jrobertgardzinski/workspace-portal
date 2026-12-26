package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.identity.UserId;

import java.util.UUID;

/** What the account deletion saga says and hears. The leaver is the user whose account goes. */
public sealed interface SagaMessage {

    record AccountDeletionRequested(UUID accountsSagaId, UserId leaver, String email) implements SagaMessage {}

    record HideContent(UUID sagaId, UserId leaver) implements SagaMessage {}

    record ContentHidden(UUID sagaId, UserId leaver, String participant) implements SagaMessage {}

    /** Everything of the leaver's is hidden, so the account may go. */
    record EverythingHidden(UUID sagaId, UUID accountsSagaId, String email) implements SagaMessage {}

    record AccountGone(UUID sagaId) implements SagaMessage {}

    record AccountStays(UUID sagaId) implements SagaMessage {}

    record DestroyContent(UserId leaver) implements SagaMessage {}

    record RestoreContent(UserId leaver) implements SagaMessage {}
}
