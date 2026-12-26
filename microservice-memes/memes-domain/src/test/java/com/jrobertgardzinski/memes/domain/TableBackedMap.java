package com.jrobertgardzinski.memes.domain;

import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * A {@link Map} whose rows live in an {@link InMemoryTable}, for the fakes here whose rows were a map
 * before they had to roll back: the fake, a subclass of it or the erasure axis it shares the rows
 * with goes on speaking {@code Map}, and every write lands in the table, so it is taken back with
 * the transaction it was made in.
 *
 * <p>Nothing reaches the rows past {@link InMemoryTable#put} and {@link InMemoryTable#remove}: an
 * entry handed out refuses {@code setValue}, and an iterator walks a copy of the rows, so removing
 * through it is one more call to the table. The values must be immutable, as the table's are.
 * Null values are not supported — the table cannot tell one from a missing row.
 */
final class TableBackedMap<K, V> extends AbstractMap<K, V> {

    private final InMemoryTable<K, V> table;

    TableBackedMap(InMemoryTable<K, V> table) {
        this.table = table;
    }

    @Override
    @SuppressWarnings("unchecked") // a key of another type is simply not found, as in any map
    public V get(Object key) {
        return table.find((K) key).orElse(null);
    }

    @Override
    public boolean containsKey(Object key) {
        return get(key) != null;
    }

    @Override
    public V put(K key, V value) {
        V was = get(key);
        table.put(key, value);
        return was;
    }

    @Override
    @SuppressWarnings("unchecked") // as in get
    public V remove(Object key) {
        V was = get(key);
        table.remove((K) key);
        return was;
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return new AbstractSet<>() {

            @Override
            public Iterator<Entry<K, V>> iterator() {
                Iterator<Entry<K, V>> rows = table.snapshot().entrySet().iterator();
                return new Iterator<>() {

                    private K last;

                    @Override
                    public boolean hasNext() {
                        return rows.hasNext();
                    }

                    @Override
                    public Entry<K, V> next() {
                        Entry<K, V> row = rows.next();
                        last = row.getKey();
                        return row;
                    }

                    @Override
                    public void remove() {
                        if (last == null) {
                            throw new IllegalStateException("next() first, and once per remove()");
                        }
                        table.remove(last);
                        last = null;
                    }
                };
            }

            @Override
            public int size() {
                return table.all().size();
            }
        };
    }
}
