package com.jrobertgardzinski.memes.domain;

import java.util.Optional;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The stand-in these use-case tests run on, held to the same promises as the real adapter. */
@Epic("Architecture")
@Feature("A stand-in behaves like the adapter it stands in for")
class FakeMemeErasureTest extends MemeErasureContractTest {

    private final FakeTransactions database = new FakeTransactions();
    private final Map<String, Meme> memes = new HashMap<>();
    private final FakeMemeErasure erasure = new FakeMemeErasure(database, memes);

    @Override
    protected MemeErasure erasure() {
        return erasure;
    }

    @Override
    protected void givenActiveMeme(String id, Optional<UserId> authorId) {
        memes.put(id, new Meme(id, authorId, "png", new byte[]{1}));
    }

    @Test
    @DisplayName("a mark made in a transaction that rolls back is taken back with it")
    void a_mark_rolls_back_with_the_database() {
        UserId author = UserId.random();
        givenActiveMeme("rolled-back", Optional.of(author));

        assertThrows(IllegalStateException.class, () -> database.inTransaction(() -> {
            erasure.store(erasure.activeOf(author).get(0)
                    .markForErasure(Instant.parse("2026-09-24T12:00:00Z")));
            throw new IllegalStateException("the transaction breaks after the write");
        }));

        assertFalse(erasure.isMarked("rolled-back"));
        assertEquals(1, erasure.activeOf(author).size());
    }
}
