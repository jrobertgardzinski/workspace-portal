package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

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
public class SavedItems extends ContentService {
    private static final String LIST = "favourites";

    private final FakeCollectionRepository repository;
    private final MarkUserItemsForErasure hide;
    private final RestoreUserItems restore;
    private final PurgeUserItems destroy;
    private final CollectionsDeletionParticipant cascade;

    public SavedItems(Process process) {
        super(process);
        repository = new FakeCollectionRepository(process.database);
        hide = new MarkUserItemsForErasure(repository, Clock.systemUTC());
        restore = new RestoreUserItems(repository);
        destroy = new PurgeUserItems(repository);
        cascade = new CollectionsDeletionParticipant(new PurgeDeletedItem(repository));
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
        cascade.handle(event);
    }

    /** The comments are gone, so nobody's list points at them. */
    public void on(CommentsDeleted event) {
        cascade.handle(event);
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

    @Override
    protected void hiding(UserId leaver) {
        hide.execute(leaver);
    }

    @Override
    protected void restoring(UserId leaver) {
        restore.execute(leaver);
    }

    @Override
    protected void destroying(UserId leaver) {
        destroy.execute(leaver);
    }
}
