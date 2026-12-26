package com.jrobertgardzinski.portal.lab.playground.deletion;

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

import java.time.Clock;
import java.util.UUID;

/** The user-collections BC: the real use cases on fake ports. */
class SavedItems extends ContentService {
    private static final String LIST = "favourites";

    private final FakeCollectionRepository repository;
    private final MarkUserItemsForErasure hide;
    private final RestoreUserItems restore;
    private final PurgeUserItems destroy;
    private final CollectionsDeletionParticipant cascade;

    SavedItems(Process process) {
        super(process);
        repository = new FakeCollectionRepository(process.database);
        hide = new MarkUserItemsForErasure(repository, Clock.systemUTC());
        restore = new RestoreUserItems(repository);
        destroy = new PurgeUserItems(repository);
        cascade = new CollectionsDeletionParticipant(new PurgeDeletedItem(repository));
    }

    @Override
    void post(UserId author) {
        String somebodysMeme = UUID.randomUUID().toString();
        saveMeme(somebodysMeme, author);
    }

    void saveMeme(String memeId, UserId who) {
        repository.add(who, LIST, meme(memeId));
    }

    void saveComment(String commentId, UserId who) {
        repository.add(who, LIST, comment(commentId));
    }

    /** The meme is gone, so nobody's list points at it. */
    void on(MemeDeleted event) {
        cascade.handle(event);
    }

    /** The comments are gone, so nobody's list points at them. */
    void on(CommentsDeleted event) {
        cascade.handle(event);
    }

    boolean hasMeme(String memeId, UserId who) {
        return repository.list(who, LIST).contains(meme(memeId));
    }

    boolean hasComment(String commentId, UserId who) {
        return repository.list(who, LIST).contains(comment(commentId));
    }

    private static ItemRef meme(String id) {
        return new ItemRef(CollectionsDeletionParticipant.MEME_ITEM_TYPE, id);
    }

    private static ItemRef comment(String id) {
        return new ItemRef(CollectionsDeletionParticipant.COMMENT_ITEM_TYPE, id);
    }

    @Override
    boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }

    @Override
    void hiding(UserId leaver) {
        hide.execute(leaver);
    }

    @Override
    void restoring(UserId leaver) {
        restore.execute(leaver);
    }

    @Override
    void destroying(UserId leaver) {
        destroy.execute(leaver);
    }
}
