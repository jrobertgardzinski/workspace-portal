package com.jrobertgardzinski.portal.lab.playground.deletion.portal;

import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Accounts;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Comments;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.ContentService;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Memes;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Offboarding;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.AccountDeletionRequested;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.AccountGone;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.AccountStays;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.ContentHidden;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.DestroyContent;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.EverythingHidden;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.HideContent;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage.RestoreContent;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SagaMessage;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.SavedItems;

import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The BCs put together. Every difference between the architectures is a switch in this class. */
public class Portal {
    private final Architecture architecture;
    private final InMemoryBroker<Object> broker = new InMemoryBroker<>(event -> "deletions");
    public final Accounts accounts;
    public final Memes memes;
    public final Comments comments;
    public final SavedItems savedItems;
    private final Offboarding offboarding;

    public Portal(Architecture architecture) {
        this.architecture = architecture;
        Process accountsProcess = new Process();
        accounts = new Accounts(accountsProcess,
                leaver -> everyContentService(service -> service.delete(leaver)), publisherIn(accountsProcess));
        Process memesProcess = processFor(Content.MEME);
        memes = new Memes(memesProcess, publisherIn(memesProcess));
        Process commentsProcess = processFor(Content.COMMENT);
        comments = new Comments(commentsProcess, publisherIn(commentsProcess));
        savedItems = new SavedItems(processFor(Content.SAVED_ITEM));
        Process offboardingProcess = new Process();
        offboarding = new Offboarding(offboardingProcess, namesOf(Content.values()), publisherIn(offboardingProcess));
        broker.subscribe(Object.class, message -> react(message.payload()));
    }

    private Process processFor(Content content) {
        return switch (architecture) {
            case MONOLITH -> accounts.process;
            case MONOLITH_WITH_SEPARATE_COMMENTS -> content == Content.COMMENT ? new Process() : accounts.process;
            case MICROSERVICES, MICROSERVICES_WITH_SAGA -> new Process();
        };
    }

    /**
     * How one BC tells the others: by calling them now, or by an event that leaves only after its commit.
     * What separate comments tell the monolith while it waits for them is their answer, so the monolith
     * acts on it in the transaction it already has open.
     */
    private Consumer<Object> publisherIn(Process process) {
        return switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES -> this::react;
            case MICROSERVICES_WITH_SAGA -> new InMemoryOutbox<>(process.database, broker)::append;
        };
    }

    private void react(Object event) {
        switch (event) {
            case MemeDeleted memeDeleted -> {
                comments.on(memeDeleted);
                savedItems.on(memeDeleted);
            }
            case CommentsDeleted commentsDeleted -> savedItems.on(commentsDeleted);
            case SagaMessage sagaMessage -> reactInSaga(sagaMessage);
            default -> throw new IllegalArgumentException("nobody listens to " + event);
        }
    }

    /** Who hears what in the account deletion saga. What comes next is production's decision, in Offboarding and Accounts. */
    private void reactInSaga(SagaMessage message) {
        switch (message) {
            case AccountDeletionRequested request -> offboarding.on(request);
            case HideContent(var sagaId, var leaver) -> Stream.of(Content.values()).forEach(content -> {
                serviceOf(content).hide(leaver);
                broker.enqueue(new ContentHidden(sagaId, leaver, content.name()));
            });
            case ContentHidden confirmation -> offboarding.on(confirmation);
            case EverythingHidden hidden -> accounts.on(hidden);
            case AccountGone answer -> offboarding.on(answer);
            case AccountStays answer -> offboarding.on(answer);
            case DestroyContent(var leaver) -> everyContentService(service -> service.destroyHidden(leaver));
            case RestoreContent(var leaver) -> everyContentService(service -> service.restore(leaver));
        }
    }

    public void deliverEvents() {
        broker.deliverAll();
    }

    public void deleteAccount(Email email) {
        switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES -> accounts.delete(email);
            case MICROSERVICES_WITH_SAGA -> {
                accounts.requestDeletion(email);
                deliverEvents();
            }
        }
    }

    private void everyContentService(Consumer<ContentService> step) {
        Stream.of(Content.values()).map(this::serviceOf).forEach(step);
    }

    private static Set<String> namesOf(Content[] contents) {
        return Stream.of(contents).map(Content::name).collect(Collectors.toSet());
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
