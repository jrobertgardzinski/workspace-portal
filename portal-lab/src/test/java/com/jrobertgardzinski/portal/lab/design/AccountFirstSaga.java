package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.domain.Recorded;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryInbox;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.orchestration.test.InMemoryTable;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Design B′, the saga in the promise's order (plan §5): hide everything → delete the account → only
 * then destroy; and when the account refuses, give everything back. It shares B's participants and
 * the use cases on both sides. What is new is the lab's: three sentences
 * ({@link Message.ContentHidden}, {@link Message.AccountGone}, {@link Message.AccountStays}) and the
 * scenarios that say and hear them.
 *
 * <p>Two rules carry it through a broker that redelivers and reorders:
 * <ul>
 *   <li>identity answers with the account's fate as it stands after its step. A refusal rolls the
 *       deletion back, so a second step unlocks the account and says it stayed;</li>
 *   <li>a part that confirms a hiding after the fate is known has hidden again (a MARK delivered
 *       late, or re-commanded by a replayed fact), so it hears the fate again: RESTORE or ERASE.</li>
 * </ul>
 */
public final class AccountFirstSaga {

    public static final String NAME = "B′";

    private enum Fate { GONE, STAYS }

    private final World world;
    private final FakeSagaStore cases;
    private final SagaAnnouncer commands;
    private final InMemoryOutbox<Wire.Post> offboardingSays;
    private final InMemoryOutbox<Wire.Post> identitySays;
    private final InMemoryTable<UUID, Fate> fates;
    private final BeginOffboarding begin;
    private final RecordConfirmation confirm;
    private final boolean repeatsTheFate;
    private final boolean keepsARefusedAccount;

    private AccountFirstSaga(World world, boolean repeatsTheFate, boolean keepsARefusedAccount) {
        this.world = world;
        this.repeatsTheFate = repeatsTheFate;
        this.keepsARefusedAccount = keepsARefusedAccount;
        Wire wire = world.wire();

        // ---- offboarding: B's use cases, the lab's scenarios, and each case's fate, all in its database
        FakeTransactions offboarding = world.architecture().database(Parts.OFFBOARDING);
        this.cases = new FakeSagaStore(offboarding);
        this.offboardingSays = new InMemoryOutbox<>(offboarding, wire.topics());
        this.commands = new SagaAnnouncerOnRecords(offboardingSays::append, SagaAnnouncerOnRecords.markUnsentOn(wire));
        this.fates = new InMemoryTable<>(offboarding);
        Set<String> participants = Set.copyOf(ContentFirstSaga.PARTICIPANTS);
        this.begin = new BeginOffboarding(cases, participants);
        this.confirm = new RecordConfirmation(cases, participants);
        OrchestrationRunner offboardingRuns = world.architecture().runner(Parts.OFFBOARDING);
        wire.consume(Parts.OFFBOARDING, Wire.SECURITY_EVENTS, post -> {
            switch (post.message()) {
                case Message.AccountDeletionRequested fact -> offboardingRuns.run(new Open(), OffboardingGlue.opening(fact));
                case Message.AccountGone gone -> offboardingRuns.run(new Decide(), new Decision(gone.caseId(), Fate.GONE));
                case Message.AccountStays stays -> offboardingRuns.run(new Decide(), new Decision(stays.caseId(), Fate.STAYS));
                default -> { }
            }
        });
        for (String participant : ContentFirstSaga.PARTICIPANTS) {
            wire.consume(Parts.OFFBOARDING, topicOf(participant), post -> {
                if (post.message() instanceof Message.Confirmation confirmation) {
                    offboardingRuns.run(new Record(), OffboardingGlue.recording(confirmation, participant));
                }
            });
        }

        SweepOverdue overdue = new SweepOverdue(cases, SweepOverdue.DEFAULT_PURGE_TIMEOUT);
        world.everyTick(() -> offboardingRuns.run(new Sweep(overdue), null));

        ContentFirstSaga.participantsReadCommands(world);

        // ---- identity: deletes the account, or keeps it when it refuses, once per message id
        FakeTransactions identity = world.identity().database();
        this.identitySays = new InMemoryOutbox<>(identity, wire.topics());
        OrchestrationRunner identityRuns =
                new OrchestrationRunner(identity, OrchestrationListener.NONE, new InMemoryInbox(identity));
        wire.consume(ContentFirstSaga.IDENTITY_GROUP, Wire.OFFBOARDING_EVENTS, post -> {
            if (post.message() instanceof Message.ContentHidden hidden) {
                try {
                    identityRuns.runOnce(hidden.id(), new DeleteTheAccount(), hidden);
                } catch (Architecture.DistributedTransaction notDeployable) {
                    throw notDeployable;   // the architecture refusing the arrangement, not the account refusing
                } catch (RuntimeException refused) {
                    if (!keepsARefusedAccount) {
                        throw refused;
                    }
                    // rolled back, the inbox's word included: the same message settles it the other way
                    identityRuns.runOnce(hidden.id(), new KeepTheAccount(), hidden);
                }
            }
        });
    }

    /** What {@code Run} hands the product's scenario: the deletion begun with the portal awaited, as in B. */
    public static ContentPurge closing(World world) {
        return new AccountFirstSaga(world, true, true).purge();
    }

    /** A control: B′ without its second rule — a part that hides after the fate is known is not told again. */
    public static ContentPurge forgettingLateHiders(World world) {
        return new AccountFirstSaga(world, false, true).purge();
    }

    /** A control: B′ without its first rule — a refused deletion is retried until the broker gives up. */
    public static ContentPurge retryingARefusal(World world) {
        return new AccountFirstSaga(world, true, false).purge();
    }

    private ContentPurge purge() {
        return closure -> world.identity().beginAccountDeletion(true).execute(closure);
    }

    // ---- offboarding's scenarios

    /** A fact opens, joins or replays a case, and the parts are told to hide — unless the fate is known. */
    private final class Open extends AllOrNothing<OpenOffboarding.Input, UUID> {
        @Override
        protected UUID execute(OpenOffboarding.Input fact) {
            UUID userId = fact.userIdCandidate().get();
            String policy = fact.policyCandidate().get().orElse(null);
            String initiatedBy = fact.initiatedByCandidate().get();
            UUID caseId = begin.execute(fact.factIdCandidate().get(), fact.emailCandidate().get(), policy,
                    fact.securitySagaIdCandidate().get().orElse(null), initiatedBy, userId, now()).sagaId();
            if (fates.find(caseId).isEmpty()) {
                commands.commandMark(caseId, userId, policy, initiatedBy);
            }
            return caseId;
        }
    }

    /**
     * A part has hidden. The last one to do so completes the case, and identity hears that the
     * content is hidden, and nothing more. A part that hid after the fate was known hears it again.
     */
    private final class Record extends AllOrNothing<RecordPurgeConfirmation.Input, Boolean> {
        @Override
        protected Boolean execute(RecordPurgeConfirmation.Input confirmation) {
            Optional<UUID> caseId = confirmation.sagaIdCandidate().get();
            Optional<Fate> known = caseId.flatMap(fates::find);
            if (known.isPresent()) {
                if (repeatsTheFate) {
                    command(caseId.get(), known.get());
                }
                return false;
            }
            Optional<Recorded> recorded = confirm.execute(confirmation.userIdCandidate().get(),
                    caseId.orElse(null), confirmation.participantCandidate().get(), now());
            recorded.filter(Recorded::completedSaga).ifPresent(done -> offboardingSays.append(new Wire.Post(
                    Wire.OFFBOARDING_EVENTS, String.valueOf(done.userId()), new Message.ContentHidden(
                    nameOf(done.sagaId() + "|hidden"), done.sagaId().toString(), done.email(),
                    done.securitySagaId() == null ? null : done.securitySagaId().toString(),
                    String.valueOf(done.userId())))));
            return recorded.map(Recorded::completedSaga).orElse(false);
        }
    }

    /**
     * The schedule, on B's use case: a case unanswered for 120 s is re-commanded, three times, then
     * given up — unless its MARK has not left yet. A case given up on is decided as if the account
     * had stayed, for good: the parts bring back what they hid. Identity is not told; its own clock
     * gives the account back.
     */
    private final class Sweep extends AllOrNothing<Void, Integer> {

        private final SweepOverdue overdue;

        Sweep(SweepOverdue overdue) {
            this.overdue = overdue;
        }

        @Override
        protected Integer execute(Void nothing) {
            Instant now = now();
            SweepOverdue.Swept swept = overdue.execute(now, commands::markStillWaiting);
            for (Retry retry : swept.retries()) {
                if (overdue.charge(retry, now)) {
                    commands.commandMark(retry.sagaId(), retry.userId(), retry.policy(), retry.initiatedBy());
                }
            }
            for (Compensated givenUp : swept.compensated()) {
                if (fates.find(givenUp.sagaId()).isEmpty()) {
                    fates.put(givenUp.sagaId(), Fate.STAYS);
                    commands.commandRestore(givenUp.sagaId(), givenUp.userId());
                }
            }
            return swept.compensated().size();
        }
    }

    private record Decision(String caseId, Fate fate) {
    }

    /** Identity said what became of the account: the first word on it decides the case, for good. */
    private final class Decide extends AllOrNothing<Decision, Boolean> {
        @Override
        protected Boolean execute(Decision decision) {
            UUID caseId = UUID.fromString(decision.caseId());
            if (fates.find(caseId).isPresent()) {
                return false;
            }
            fates.put(caseId, decision.fate());
            command(caseId, decision.fate());
            return true;
        }
    }

    private void command(UUID caseId, Fate fate) {
        FakeSagaStore.Saga found = cases.all().stream().filter(saga -> saga.id.equals(caseId)).findFirst().orElseThrow();
        if (fate == Fate.GONE) {
            commands.commandErase(caseId, found.userId, found.policy, found.initiatedBy);
        } else {
            commands.commandRestore(caseId, found.userId);
        }
    }

    // ---- identity's scenarios: each ends by saying what became of the account

    /** The deletion completed, if it was still running: the account and what hangs on it go, with a goodbye. */
    private final class DeleteTheAccount extends AllOrNothing<Message.ContentHidden, Fate> {
        @Override
        protected Fate execute(Message.ContentHidden hidden) {
            Email email = Email.of(hidden.email());
            if (world.identity().deletions().complete(securitySagaOf(hidden), email.value(), now())) {
                world.identity().deleteAccount().execute(email);
                world.identity().closureAnnouncer().goodbye(email);
            }
            return say(hidden, email);
        }
    }

    /** The deletion given up, if it was still running: the account unlocked, with an apology. */
    private final class KeepTheAccount extends AllOrNothing<Message.ContentHidden, Fate> {
        @Override
        protected Fate execute(Message.ContentHidden hidden) {
            Email email = Email.of(hidden.email());
            if (world.identity().deletions().compensate(securitySagaOf(hidden), email.value(), now())) {
                world.identity().accounts().clearPendingDeletion(email);
                world.identity().closureAnnouncer().apology(email);
            }
            return say(hidden, email);
        }
    }

    private Fate say(Message.ContentHidden hidden, Email email) {
        Fate fate = world.identity().accounts().findBy(email).isPresent() ? Fate.STAYS : Fate.GONE;
        identitySays.append(new Wire.Post(Wire.SECURITY_EVENTS, email.value(), fate == Fate.GONE
                ? new Message.AccountGone(hidden.caseId(), hidden.userId())
                : new Message.AccountStays(hidden.caseId(), hidden.userId())));
        return fate;
    }

    private static Optional<UUID> securitySagaOf(Message.ContentHidden hidden) {
        return Optional.ofNullable(hidden.securitySagaId()).map(UUID::fromString);
    }

    private static String topicOf(String participant) {
        return switch (participant) {
            case Parts.MEMES -> Wire.MEMES_EVENTS;
            case Parts.COMMENTS -> Wire.COMMENTS_EVENTS;
            case Parts.COLLECTIONS -> Wire.COLLECTIONS_EVENTS;
            default -> throw new IllegalArgumentException(participant);
        };
    }

    private Instant now() {
        return world.clock().instant();
    }

    private static String nameOf(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
