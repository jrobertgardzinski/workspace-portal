package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.portal.closure.Arrangement.DistributedTransaction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which work the arrangements of three parts let one transaction in identity do in comments. */
class ArrangementTest {

    private static final Set<String> TOGETHER = Set.of("{identity, comments} {memes}", "{identity, comments, memes}");

    @Test
    @DisplayName("three parts group into services five ways")
    void every_grouping() {
        assertEquals(Set.of(
                        "{identity} {comments} {memes}", "{identity, comments} {memes}", "{comments} {identity, memes}",
                        "{identity} {comments, memes}", "{identity, comments, memes}"),
                arrangementsThatAllow(arrangement -> { }));
    }

    @Test
    @DisplayName("a write there is allowed only where the two are one service")
    void a_write_in_another_part() {
        assertEquals(TOGETHER, arrangementsThatAllow(arrangement ->
                new InMemoryTable<String, String>(arrangement.database("comments")).put("anna", "first!")));
    }

    @Test
    @DisplayName("so is a transaction there")
    void a_transaction_in_another_part() {
        assertEquals(TOGETHER, arrangementsThatAllow(arrangement ->
                arrangement.database("comments").inTransaction(() -> "nested")));
    }

    @Test
    @DisplayName("a read-only transaction there is allowed everywhere: it has nothing to take back")
    void a_read_in_another_part() {
        assertEquals(5, arrangementsThatAllow(arrangement ->
                arrangement.database("comments").inReadOnlyTransaction(() -> "read")).size());
    }

    private static Set<String> arrangementsThatAllow(Consumer<Arrangement> workInComments) {
        return Arrangement.everyOf("identity", "comments", "memes")
                .filter(arrangement -> allows(arrangement, workInComments))
                .map(Arrangement::toString)
                .collect(Collectors.toSet());
    }

    private static boolean allows(Arrangement arrangement, Consumer<Arrangement> workInComments) {
        try {
            arrangement.database("identity").inTransaction(() -> {
                workInComments.accept(arrangement);
                return null;
            });
            return true;
        } catch (DistributedTransaction refused) {
            return false;
        }
    }
}
