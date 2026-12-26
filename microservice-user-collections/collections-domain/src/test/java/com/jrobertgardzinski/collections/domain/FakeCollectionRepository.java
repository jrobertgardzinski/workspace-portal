package com.jrobertgardzinski.collections.domain;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An in-memory {@link CollectionRepository} for the tests that want no JDBC at all — this module's
 * own unit tests, {@code collections-infrastructure}'s HTTP scenarios and (via this module's
 * test-jar) portal-specs. The running service never uses it. One row per (user, collection, ref) —
 * the natural key the schema makes UNIQUE — gives set semantics (idempotent save), and the table
 * remembers the order rows were saved in for a newest-first listing. Coarse {@code synchronized}
 * methods are the whole concurrency story.
 *
 * <p>It implements {@link ItemErasure} as well, and the marks live in their OWN table rather than on
 * the refs — for the same reason the schema keeps the status on the row and the view does the
 * hiding: {@link #list} must not see a marked ref, and everything not in {@code marks} is ACTIVE.
 * {@link ItemErasureContractTest} holds this class and the JDBC adapter to the same promises.
 *
 * <p>It rolls back with the database it is given: the rows and the marks are two
 * {@link InMemoryTable}s on it.
 */
public class FakeCollectionRepository implements CollectionRepository, ItemReferences, ItemErasure {

    /** The natural key of a row — the same three fields the schema makes UNIQUE. */
    private record Row(UserId user, String collection, ItemRef ref) {
    }

    /** The saved refs, each row its own key, in the order they were saved. */
    private final InMemoryTable<Row, Row> rows;
    private final InMemoryTable<Row, Instant> marks;

    public FakeCollectionRepository(FakeTransactions database) {
        this.rows = new InMemoryTable<>(database);
        this.marks = new InMemoryTable<>(database);
    }

    public FakeCollectionRepository() {
        this(new FakeTransactions());
    }

    @Override
    public synchronized boolean add(UserId user, String collection, ItemRef item) {
        Row row = new Row(user, collection, item);
        if (rows.find(row).isPresent()) {
            return false;
        }
        rows.put(row, row);
        return true;
    }

    @Override
    public synchronized boolean remove(UserId user, String collection, ItemRef item) {
        Row row = new Row(user, collection, item);
        // a reserved row is not the owner's to remove, exactly as in the JDBC twin: it is invisible
        // in every listing, and destroying it would leave a compensation with nothing to restore
        if (marks.find(row).isPresent() || rows.find(row).isEmpty()) {
            return false;
        }
        rows.remove(row);
        return true;
    }

    @Override
    public synchronized List<ItemRef> list(UserId user, String collection) {
        List<ItemRef> newestFirst = new ArrayList<>();
        for (Row row : rows.all()) {
            if (row.user().equals(user) && row.collection().equals(collection)
                    && marks.find(row).isEmpty()) {
                newestFirst.add(row.ref());
            }
        }
        Collections.reverse(newestFirst);
        return newestFirst;
    }

    @Override
    public synchronized List<SavedItem> activeOf(UserId user) {
        return itemsOf(user, false);
    }

    @Override
    public synchronized List<SavedItem> pendingOf(UserId user) {
        return itemsOf(user, true);
    }

    private List<SavedItem> itemsOf(UserId user, boolean marked) {
        List<SavedItem> found = new ArrayList<>();
        for (Row row : rows.all()) {
            if (row.user().equals(user) && marks.find(row).isPresent() == marked) {
                found.add(itemOf(row));
            }
        }
        return found;
    }

    @Override
    public synchronized void store(SavedItem state) {
        Row row = new Row(state.user(), state.collection(), state.ref());
        if (state.isPendingErasure()) {
            marks.put(row, state.markedForErasureAt());
        } else {
            marks.remove(row);
        }
    }

    @Override
    public synchronized int eraseMarked(UserId user) {
        int removed = 0;
        for (SavedItem reserved : pendingOf(user)) {
            Row row = new Row(user, reserved.collection(), reserved.ref());
            if (rows.find(row).isPresent()) {
                rows.remove(row);
                removed++;
            }
            marks.remove(row);
        }
        return removed;
    }

    @Override
    public synchronized List<SavedItem> pendingSince(Instant cutoff) {
        List<SavedItem> stuck = new ArrayList<>();
        for (Map.Entry<Row, Instant> mark : marks.snapshot().entrySet()) {
            if (mark.getValue().isBefore(cutoff)) {
                stuck.add(itemOf(mark.getKey()));
            }
        }
        return stuck;
    }

    /** The reservations, for a test that fingerprints the whole world (the idempotence law). */
    public synchronized Map<String, Instant> marks() {
        Map<String, Instant> flat = new HashMap<>();
        marks.snapshot().forEach((row, at) -> flat.put(
                row.user() + "/" + row.collection() + "/" + row.ref().itemType()
                        + ":" + row.ref().itemId(), at));
        return Map.copyOf(flat);
    }

    private SavedItem itemOf(Row row) {
        Instant marked = marks.find(row).orElse(null);
        return new SavedItem(row.user(), row.collection(), row.ref(),
                marked == null ? ItemStatus.ACTIVE : ItemStatus.PENDING_ERASURE, marked);
    }

    /** The item axis: every (user, collection) bucket loses the doomed refs, whatever their status. */
    @Override
    public synchronized int purge(String itemType, List<String> itemIds) {
        Set<ItemRef> doomed = new HashSet<>();
        for (String itemId : itemIds) {
            doomed.add(new ItemRef(itemType, itemId));
        }
        int removed = 0;
        for (Row row : rows.all()) {
            if (doomed.contains(row.ref())) {
                rows.remove(row);
                marks.remove(row);
                removed++;
            }
        }
        return removed;
    }
}
