package com.jrobertgardzinski.collections.application;

import com.jrobertgardzinski.collections.orchestration.ListItems;
import com.jrobertgardzinski.collections.orchestration.RemoveItem;
import com.jrobertgardzinski.collections.orchestration.SaveItem;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;

/**
 * The bridge for a user's own collections: save a reference, remove it, list them. Words in;
 * what comes back is what the scenario decided.
 *
 * <p>A scenario is not called, it is handed to the runner: the runner opens the transaction its
 * kind promises.
 */
public final class CollectionService {

    private final OrchestrationRunner runner;
    private final SaveItem saveItem;
    private final RemoveItem removeItem;
    private final ListItems listItems;

    public CollectionService(OrchestrationRunner runner, SaveItem saveItem, RemoveItem removeItem,
                             ListItems listItems) {
        this.runner = runner;
        this.saveItem = saveItem;
        this.removeItem = removeItem;
        this.listItems = listItems;
    }

    public SaveItem.Result save(UserId user, String collection, String itemType, String itemId) {
        return runner.run(
                saveItem,
                new SaveItem.Input(
                        user,
                        collection,
                        itemType,
                        itemId));
    }

    public RemoveItem.Result remove(UserId user, String collection, String itemType, String itemId) {
        return runner.run(
                removeItem,
                new RemoveItem.Input(
                        user,
                        collection,
                        itemType,
                        itemId));
    }

    public ListItems.Listing list(UserId user, String collection) {
        return runner.run(
                listItems,
                new ListItems.Input(
                        user,
                        collection));
    }
}
