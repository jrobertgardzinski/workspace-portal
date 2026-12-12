package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.collections.closure.CollectionsClosureParticipant;
import com.jrobertgardzinski.collections.deletion.CollectionsDeletionParticipant;
import com.jrobertgardzinski.collections.domain.FakeCollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.collections.usecase.MarkUserItemsForErasure;
import com.jrobertgardzinski.collections.usecase.PurgeDeletedItem;
import com.jrobertgardzinski.collections.usecase.PurgeUserItems;
import com.jrobertgardzinski.collections.usecase.RestoreUserItems;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;

import java.time.Clock;

/**
 * Collections' share of a closure: the leaver's saved references, and the pointers a meme's
 * cascade takes from everybody's lists. Collections has no outbox and no transaction: every write
 * commits alone, and its word to the saga goes out after the work, from its consumer.
 */
public final class CollectionsPart {

    public static final String LIST = "favourites";

    private final FakeCollectionRepository rows;
    private final MarkUserItemsForErasure hide;
    private final PurgeUserItems destroy;
    private final RestoreUserItems restore;

    CollectionsPart(FakeTransactions database, Clock clock) {
        this.rows = new FakeCollectionRepository(database);
        this.hide = new MarkUserItemsForErasure(rows, clock);
        this.destroy = new PurgeUserItems(rows);
        this.restore = new RestoreUserItems(rows);
    }

    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    public void destroy(UserId leaver) {
        destroy.execute(leaver);
    }

    /** Collections' side of the saga; its confirmation is its consumer's to send. */
    public CollectionsClosureParticipant closureParticipant() {
        return new CollectionsClosureParticipant(hide, restore, destroy, Observations.silent());
    }

    /** Collections' hop of a meme's cascade: pointers at what is gone go too. */
    CollectionsDeletionParticipant deletionParticipant() {
        return new CollectionsDeletionParticipant(new PurgeDeletedItem(rows));
    }

    void saved(UserId who, ItemRef item) {
        rows.add(who, LIST, item);
    }

    public FakeCollectionRepository rows() {
        return rows;
    }
}
