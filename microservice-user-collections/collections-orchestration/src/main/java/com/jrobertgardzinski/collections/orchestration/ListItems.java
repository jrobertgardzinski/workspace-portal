package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.collections.domain.CollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.ReadOnly;

import java.util.List;

/**
 * List the refs in one of a user's collections. The service returns only the opaque refs; the UI
 * hydrates the details from each source service (a since-deleted item simply shows as unavailable).
 *
 * <p>Read only.
 */
public final class ListItems extends ReadOnly<ListItems.Input, ListItems.Listing> {

    public record Input(UserId user, String collection) {
    }

    /** The refs, newest first — active ones only, which are the only kind a listing shows. */
    public record Listing(List<ItemRef> items) {
    }

    private final CollectionRepository store;

    public ListItems(CollectionRepository store) {
        this.store = store;
    }

    @Override
    protected Listing execute(Input input) {
        return new Listing(store.list(input.user(), input.collection()));
    }
}
