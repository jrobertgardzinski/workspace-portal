package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.ALICE;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.FAVOURITES;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.SAVED;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.UNSAVED;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** What each write answers, named: the boundary maps these to its status codes and nothing else. */
@Epic("Scenario")
@Feature("Saved references")
class CollectionScenariosTest {

    private final CollectionsWorld world = new CollectionsWorld();
    private final OrchestrationRunner runner = new OrchestrationRunner(world.database);

    @Test
    @DisplayName("saving what is not there saves it; saving it again says it is already there")
    void save_twice() {
        SaveItem.Input input = new SaveItem.Input(ALICE, FAVOURITES, UNSAVED.itemType(), UNSAVED.itemId());

        assertEquals(new SaveItem.Result.Saved(), runner.run(new SaveItem(world.store), input));
        assertEquals(new SaveItem.Result.AlreadySaved(), runner.run(new SaveItem(world.store), input));
        assertEquals(List.of(UNSAVED, SAVED), world.store.list(ALICE, FAVOURITES), "newest first");
    }

    @Test
    @DisplayName("removing what is there removes it; removing it again says it was not saved")
    void remove_twice() {
        RemoveItem.Input input = new RemoveItem.Input(ALICE, FAVOURITES, SAVED.itemType(), SAVED.itemId());

        assertEquals(new RemoveItem.Result.Removed(), runner.run(new RemoveItem(world.store), input));
        assertEquals(new RemoveItem.Result.NotSaved(), runner.run(new RemoveItem(world.store), input));
        assertEquals(List.of(), world.store.list(ALICE, FAVOURITES));
    }
}
