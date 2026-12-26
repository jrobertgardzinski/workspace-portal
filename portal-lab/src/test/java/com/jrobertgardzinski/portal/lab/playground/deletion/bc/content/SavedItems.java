package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.closure.ClosureOutcome;
import com.jrobertgardzinski.collections.closure.CollectionsClosureParticipant;
import com.jrobertgardzinski.collections.deletion.CollectionsDeletionParticipant;
import com.jrobertgardzinski.collections.domain.FakeCollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.collections.usecase.MarkUserItemsForErasure;
import com.jrobertgardzinski.collections.usecase.PurgeDeletedItem;
import com.jrobertgardzinski.collections.usecase.PurgeUserItems;
import com.jrobertgardzinski.collections.usecase.RestoreUserItems;
import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.ContentHidden;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Consumer;

/** The user-collections BC: production's classes on fake ports. */
public class SavedItems extends ContentService {
    public static final String NAME = "collections";
    private static final String LIST = "favourites";

    private final FakeCollectionRepository repository;
    private final CollectionsClosureParticipant accountDeletion;
    private final CollectionsDeletionParticipant memeDeletion;
    private final Consumer<Object> publish;

    public SavedItems(Process process, Consumer<Object> publish) {
        super(process);
        this.publish = publish;
        repository = new FakeCollectionRepository(process.database);
        accountDeletion = new CollectionsClosureParticipant(
                new MarkUserItemsForErasure(repository, Clock.systemUTC()),
                new RestoreUserItems(repository),
                new PurgeUserItems(repository),
                Observations.silent());
        memeDeletion = new CollectionsDeletionParticipant(new PurgeDeletedItem(repository));
    }

    @Override
    public void post(UserId author) {
        String somebodysMeme = UUID.randomUUID().toString();
        saveMeme(somebodysMeme, author);
    }

    public void saveMeme(String memeId, UserId who) {
        repository.add(who, LIST, meme(memeId));
    }

    public void saveComment(String commentId, UserId who) {
        repository.add(who, LIST, comment(commentId));
    }

    /** The meme is gone, so nobody's list points at it. */
    public void on(MemeDeleted event) {
        memeDeletion.handle(event);
    }

    /** Production's class leaves the confirmation to whoever called it, so it is published here. */
    @Override
    public void on(ClosureCommand command) {
        if (accountDeletion.handle(command) instanceof ClosureOutcome.Reserved) {
            publish.accept(new ContentHidden(UUID.fromString(command.sagaId()), command.userId(), NAME));
        }
    }

    /** The comments are gone, so nobody's list points at them. */
    public void on(CommentsDeleted event) {
        memeDeletion.handle(event);
    }

    public boolean hasMeme(String memeId, UserId who) {
        return repository.list(who, LIST).contains(meme(memeId));
    }

    public boolean hasComment(String commentId, UserId who) {
        return repository.list(who, LIST).contains(comment(commentId));
    }

    private static ItemRef meme(String id) {
        return new ItemRef(CollectionsDeletionParticipant.MEME_ITEM_TYPE, id);
    }

    private static ItemRef comment(String id) {
        return new ItemRef(CollectionsDeletionParticipant.COMMENT_ITEM_TYPE, id);
    }

    @Override
    public boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    public boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }
}
