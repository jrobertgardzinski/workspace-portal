package com.jrobertgardzinski.portal.lab.playground.deletion.portal;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.accounts.Accounts;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Comments;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.ContentService;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Memes;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.Offboarding;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountDeletionRequested;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountGone;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.AccountStays;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.ContentHidden;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.EverythingHidden;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.SavedItems;

import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The BCs put together. Every difference between the architectures is a switch in this class. */
public class Portal {
    private final Architecture architecture;
    private final InMemoryBroker<Object> broker = new InMemoryBroker<>();
    public final Accounts accounts;
    public final Memes memes;
    public final Comments comments;
    public final SavedItems savedItems;
    private final Offboarding offboarding;

    public Portal(Architecture architecture) {
        this.architecture = architecture;
        Process monolith = new Process(); // the monolith's process, when there is a monolith
        Process accountsProcess = processForAccounts(monolith);
        accounts = new Accounts(accountsProcess,
                leaver -> everyContentService(service -> service.delete(leaver)), publisherIn(accountsProcess));
        Process memesProcess = processFor(Content.MEME, monolith);
        memes = new Memes(memesProcess, publisherIn(memesProcess));
        Process commentsProcess = processFor(Content.COMMENT, monolith);
        comments = new Comments(commentsProcess, publisherIn(commentsProcess));
        Process savedItemsProcess = processFor(Content.SAVED_ITEM, monolith);
        savedItems = new SavedItems(savedItemsProcess, publisherIn(savedItemsProcess));
        Process offboardingProcess = processForOffboarding(monolith);
        offboarding = new Offboarding(offboardingProcess, Set.of(Memes.NAME, Comments.NAME, SavedItems.NAME),
                publisherIn(offboardingProcess));
        broker.subscribe(Object.class, this::react);
    }

    private Process processForAccounts(Process monolith) {
        return switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS -> monolith;
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA, MICROSERVICES, MICROSERVICES_WITH_SAGA -> new Process();
        };
    }

    private Process processFor(Content content, Process monolith) {
        return switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA -> monolith;
            case MONOLITH_WITH_SEPARATE_COMMENTS -> content == Content.COMMENT ? new Process() : monolith;
            case MICROSERVICES, MICROSERVICES_WITH_SAGA -> new Process();
        };
    }

    /** The saga's coordinator is a part of the portal: where the portal is a monolith, it runs inside it. */
    private Process processForOffboarding(Process monolith) {
        return switch (architecture) {
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA -> monolith;
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES, MICROSERVICES_WITH_SAGA -> new Process();
        };
    }

    /**
     * How one BC tells the others: by calling them now, or by an event that leaves only after its commit.
     * Where the accounts are apart and there is a saga, only what they and the monolith say to each other
     * waits for a commit: inside the monolith a BC calls the others now.
     * What separate comments tell the monolith while it waits for them is their answer, so the monolith
     * acts on it in the transaction it already has open.
     */
    private Consumer<Object> publisherIn(Process process) {
        return switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES -> this::react;
            case MICROSERVICES_WITH_SAGA -> new InMemoryOutbox<>(process.database, broker)::append;
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA -> {
                Consumer<Object> afterCommit = new InMemoryOutbox<>(process.database, broker)::append;
                yield event -> {
                    if (isBetweenAccountsAndMonolith(event)) {
                        afterCommit.accept(event);
                    } else {
                        react(event);
                    }
                };
            }
        };
    }

    /**
     * The saga's messages, except the content services' confirmations:
     * those go to the coordinator, which is inside the monolith.
     */
    private static boolean isBetweenAccountsAndMonolith(Object event) {
        return event instanceof SagaMessage && !(event instanceof ContentHidden);
    }

    private void react(Object event) {
        switch (event) {
            case MemeDeleted memeDeleted -> {
                // the saved items first: in production each service has its own queue, so failing comments do not hold them back
                savedItems.on(memeDeleted);
                comments.on(memeDeleted);
            }
            case CommentsDeleted commentsDeleted -> savedItems.on(commentsDeleted);
            case ClosureCommand command -> everyContentService(service -> service.on(command));
            case SagaMessage sagaMessage -> reactInSaga(sagaMessage);
            default -> throw new IllegalArgumentException("nobody listens to " + event);
        }
    }

    /** Who hears what in the account deletion saga. What comes next is production's decision. */
    private void reactInSaga(SagaMessage message) {
        switch (message) {
            case AccountDeletionRequested request -> offboarding.on(request);
            case ContentHidden confirmation -> offboarding.on(confirmation); // without a saga nobody asked, and it is ignored
            case EverythingHidden hidden -> accounts.on(hidden);
            case AccountGone answer -> offboarding.on(answer);
            case AccountStays answer -> offboarding.on(answer);
        }
    }

    public void deliverEvents() {
        broker.deliverAll();
    }

    public void deleteAccount(Email email) {
        switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES -> accounts.delete(email);
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA, MICROSERVICES_WITH_SAGA -> accounts.requestDeletion(email);
        }
    }

    private void everyContentService(Consumer<ContentService> step) {
        Stream.of(Content.values()).map(this::serviceOf).forEach(step);
    }

    private ContentService serviceOf(Content content) {
        return switch (content) {
            case MEME -> memes;
            case COMMENT -> comments;
            case SAVED_ITEM -> savedItems;
        };
    }

    public void post(UserId author, Set<Content> posted) {
        posted.forEach(content -> serviceOf(content).post(author));
    }

    public Set<Content> visibleContentOf(UserId author) {
        return contentWhere(service -> service.hasVisible(author));
    }

    public Set<Content> hiddenContentOf(UserId author) {
        return contentWhere(service -> service.hasHidden(author));
    }

    private Set<Content> contentWhere(Predicate<ContentService> holds) {
        return Stream.of(Content.values())
                .filter(content -> holds.test(serviceOf(content)))
                .collect(Collectors.toSet());
    }
}
