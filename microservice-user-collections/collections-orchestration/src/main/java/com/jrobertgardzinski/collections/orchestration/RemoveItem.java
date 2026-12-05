package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.collections.domain.CollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.AllOrNothing;

/**
 * Remove a reference from one of a user's collections. Idempotent: removing what is not there
 * answers {@link Result.NotSaved} rather than failing.
 *
 * <p>All or nothing: the row is found and removed in one transaction.
 */
public final class RemoveItem extends AllOrNothing<RemoveItem.Input, RemoveItem.Result> {

    /** The words the boundary was given, already measured against the columns they go into. */
    public record Input(UserId user, String collection, String itemType, String itemId) {
    }

    public sealed interface Result {

        record Removed() implements Result {
        }

        record NotSaved() implements Result {
        }
    }

    private final CollectionRepository store;

    public RemoveItem(CollectionRepository store) {
        this.store = store;
    }

    @Override
    protected Result execute(Input input) {
        ItemRef item = new ItemRef(input.itemType(), input.itemId());
        return store.remove(input.user(), input.collection(), item)
                ? new Result.Removed()
                : new Result.NotSaved();
    }
}
