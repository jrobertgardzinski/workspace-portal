package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;

import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The BCs put together. Every difference between the architectures is a switch in this class. */
class Portal {
    private final Architecture architecture;
    private final InMemoryBroker<Object> broker = new InMemoryBroker<>(event -> "deletions");
    final Accounts accounts;
    final Memes memes;
    final Comments comments;
    final SavedItems savedItems;

    Portal(Architecture architecture) {
        this.architecture = architecture;
        accounts = new Accounts(new Process(), switch (architecture) {
            case MONOLITH, MICROSERVICES -> leaver -> everyContentService(service -> service.delete(leaver));
            case MICROSERVICES_WITH_SAGA -> leaver -> everyContentService(service -> service.hide(leaver));
        });
        Process memesProcess = processForContent();
        memes = new Memes(memesProcess, publisherIn(memesProcess));
        Process commentsProcess = processForContent();
        comments = new Comments(commentsProcess, publisherIn(commentsProcess));
        savedItems = new SavedItems(processForContent());
        broker.subscribe(Object.class, message -> react(message.payload()));
    }

    private Process processForContent() {
        return switch (architecture) {
            case MONOLITH -> accounts.process;
            case MICROSERVICES, MICROSERVICES_WITH_SAGA -> new Process();
        };
    }

    /** How one BC tells the others: by calling them now, or by an event that leaves only after its commit. */
    private Consumer<Object> publisherIn(Process process) {
        return switch (architecture) {
            case MONOLITH, MICROSERVICES -> this::react;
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
            default -> throw new IllegalArgumentException("nobody listens to " + event);
        }
    }

    void deliverEvents() {
        broker.deliverAll();
    }

    void deleteAccount(Email email) {
        switch (architecture) {
            case MONOLITH, MICROSERVICES -> accounts.delete(email);
            case MICROSERVICES_WITH_SAGA -> deleteAccountWithSaga(email);
        }
    }

    /** Hide the content, delete the account, and only then destroy what was hidden. */
    private void deleteAccountWithSaga(Email email) {
        UserId leaver = accounts.idOf(email);
        try {
            accounts.delete(email); // hides the content on its way
        } catch (RuntimeException accountStays) {
            everyContentService(service -> service.restore(leaver)); // the compensation
            throw accountStays;
        }
        everyContentService(service -> service.destroyHidden(leaver));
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

    void post(UserId author, Set<Content> posted) {
        posted.forEach(content -> serviceOf(content).post(author));
    }

    Set<Content> visibleContentOf(UserId author) {
        return contentWhere(service -> service.hasVisible(author));
    }

    Set<Content> hiddenContentOf(UserId author) {
        return contentWhere(service -> service.hasHidden(author));
    }

    private Set<Content> contentWhere(Predicate<ContentService> holds) {
        return Stream.of(Content.values())
                .filter(content -> holds.test(serviceOf(content)))
                .collect(Collectors.toSet());
    }
}
