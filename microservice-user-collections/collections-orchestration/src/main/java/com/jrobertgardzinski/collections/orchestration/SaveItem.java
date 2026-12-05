package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.collections.domain.CollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.AllOrNothing;

/**
 * Save a reference into one of a user's collections. Idempotent: saving what is already there
 * answers {@link Result.AlreadySaved} rather than failing, so a retried PUT is harmless.
 *
 * <p>All or nothing: the question "is it there already" and the row that answers it are one
 * transaction.
 */
public final class SaveItem extends AllOrNothing<SaveItem.Input, SaveItem.Result> {

    /** The words the boundary was given, already measured against the columns they go into. */
    public record Input(UserId user, String collection, String itemType, String itemId) {
    }

    public sealed interface Result {

        record Saved() implements Result {
        }

        record AlreadySaved() implements Result {
        }
    }

    private final CollectionRepository store;

    public SaveItem(CollectionRepository store) {
        this.store = store;
    }

    @Override
    protected Result execute(Input input) {
        ItemRef item = new ItemRef(input.itemType(), input.itemId());
        return store.add(input.user(), input.collection(), item)
                ? new Result.Saved()
                : new Result.AlreadySaved();
    }
}
