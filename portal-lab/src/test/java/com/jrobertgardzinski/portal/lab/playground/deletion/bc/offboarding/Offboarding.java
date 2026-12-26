package com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SettleContent;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.ContentService;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountDeletionRequested;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountGone;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountStays;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.ContentHidden;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.EverythingHidden;

import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** The offboarding BC: production's saga decides what comes next; here it only hears and speaks through messages. */
public class Offboarding {
    private final OrchestrationRunner runner;
    private final OpenOffboarding open;
    private final RecordPurgeConfirmation recordConfirmation;
    private final SettleContent settleContent;

    public Offboarding(Process process, Set<String> participants, Consumer<Object> publish) {
        runner = new OrchestrationRunner(process.database);
        var sagas = new FakeSagaStore(process.database);
        var announcer = new PublishingAnnouncer(publish);
        open = new OpenOffboarding(new BeginOffboarding(sagas, participants), announcer, Clock.systemUTC());
        recordConfirmation = new RecordPurgeConfirmation(
                new RecordConfirmation(sagas, participants), announcer, Clock.systemUTC());
        settleContent = new SettleContent(new DecideByAccountFate(sagas), announcer, Clock.systemUTC());
    }

    public void on(AccountDeletionRequested request) {
        runner.run(open, new OpenOffboarding.Input(UUID::randomUUID, request::email,
                () -> Optional.of(request.accountsSagaId()), Optional::empty, () -> request.leaver().value(), () -> "SELF"));
    }

    public void on(ContentHidden confirmation) {
        runner.run(recordConfirmation, new RecordPurgeConfirmation.Input(() -> confirmation.leaver().value(),
                () -> Optional.of(confirmation.sagaId()), confirmation::participant));
    }

    public void on(AccountGone answer) {
        runner.run(settleContent, new SettleContent.Input(answer::sagaId, AccountFate.GONE));
    }

    public void on(AccountStays answer) {
        runner.run(settleContent, new SettleContent.Input(answer::sagaId, AccountFate.STAYS));
    }

    /** Production's port for everything the saga says, answered with messages. */
    private record PublishingAnnouncer(Consumer<Object> publish) implements SagaAnnouncer {

        @Override
        public void commandMark(UUID sagaId, UUID leaver, String policy, String initiatedBy) {
            publish.accept(ContentService.command(ClosureMessages.PURGE_USER_CONTENT, sagaId, new UserId(leaver)));
        }

        @Override
        public void commandErase(UUID sagaId, UUID leaver, String policy, String initiatedBy) {
            publish.accept(ContentService.command(ClosureMessages.ERASE_USER_CONTENT, sagaId, new UserId(leaver)));
        }

        @Override
        public void commandRestore(UUID sagaId, UUID leaver) {
            publish.accept(ContentService.command(ClosureMessages.RESTORE_USER_CONTENT, sagaId, new UserId(leaver)));
        }

        @Override
        public void announcePurged(UUID sagaId, UUID leaver, String email, UUID accountsSagaId) {
            publish.accept(new EverythingHidden(sagaId, accountsSagaId, email));
        }

        @Override
        public void announcePurgeFailed(UUID sagaId, UUID leaver, String email, UUID accountsSagaId,
                                        Set<String> confirmed) {
            throw new UnsupportedOperationException("only a participant that stays silent leads here");
        }

        @Override
        public boolean markStillWaiting(UUID sagaId, UUID leaver) {
            return false;
        }
    }
}
