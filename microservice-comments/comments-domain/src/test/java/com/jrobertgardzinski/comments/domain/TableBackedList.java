package com.jrobertgardzinski.comments.domain;

import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.AbstractList;
import java.util.List;

/**
 * A {@link List} whose rows live in an {@link InMemoryTable}, keyed by a running counter, for the
 * fakes here whose rows were a list before they had to roll back: the fake, a subclass of it or the
 * erasure axis it shares the rows with goes on speaking {@code List}, and every write lands in the
 * table, so it is taken back with the transaction it was made in.
 *
 * <p>A list keeps duplicates and its order, and so does this: each row added gets a key of its own,
 * appended after every other, and {@link #set} keeps a row where it was. A row goes in at the end
 * only — {@code add(index, row)} anywhere else is refused, as nothing here needs it. The values must
 * be immutable, as the table's are.
 */
final class TableBackedList<V> extends AbstractList<V> {

    private final InMemoryTable<Long, V> table;
    /** The next row's key. A rollback does not wind it back: a key only has to be new. */
    private long next;

    TableBackedList(InMemoryTable<Long, V> table) {
        this.table = table;
    }

    @Override
    public V get(int index) {
        return table.all().get(index);
    }

    @Override
    public int size() {
        return table.all().size();
    }

    @Override
    public V set(int index, V row) {
        Long key = keyAt(index);
        V was = get(index);
        table.put(key, row);
        return was;
    }

    @Override
    public void add(int index, V row) {
        if (index != size()) {
            throw new UnsupportedOperationException("a row goes in at the end, not at " + index);
        }
        table.put(next++, row);
    }

    @Override
    public V remove(int index) {
        Long key = keyAt(index);
        V was = get(index);
        table.remove(key);
        return was;
    }

    private Long keyAt(int index) {
        return List.copyOf(table.snapshot().keySet()).get(index);
    }
}
