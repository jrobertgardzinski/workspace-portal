package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.collections.domain.FakeCollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.collections.usecase.MarkUserItemsForErasure;
import com.jrobertgardzinski.collections.usecase.PurgeUserItems;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;

import java.time.Clock;

/** Collections' share of a closure: the leaver's saved references. */
public final class CollectionsPart {

    static final String LIST = "favourites";

    private final FakeCollectionRepository rows;
    private final MarkUserItemsForErasure hide;
    private final PurgeUserItems destroy;

    CollectionsPart(FakeTransactions database, Clock clock) {
        this.rows = new FakeCollectionRepository(database);
        this.hide = new MarkUserItemsForErasure(rows, clock);
        this.destroy = new PurgeUserItems(rows);
    }

    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    public void destroy(UserId leaver) {
        destroy.execute(leaver);
    }

    void saved(UserId who, ItemRef item) {
        rows.add(who, LIST, item);
    }

    FakeCollectionRepository rows() {
        return rows;
    }
}
