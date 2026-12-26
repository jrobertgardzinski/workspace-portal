package com.jrobertgardzinski.comments.domain;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.voting.VoteDirection;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The stand-in the closure specs run on, held to the same promises as the real adapter — including
 * the ones the account closure leans on: the leaver's ballots are retracted BEFORE any score is
 * read, and a mock answers all of that with zero.
 */
@Epic("Architecture")
@Feature("A stand-in behaves like the adapter it stands in for")
class FakeCommentVotesTest extends CommentVotesContractTest {

    private final FakeTransactions database = new FakeTransactions();
    private final FakeCommentVotes votes = new FakeCommentVotes(database);

    @Override
    protected CommentVotes votes() {
        return votes;
    }

    @Override
    protected void givenVotableComment(String commentId) {
        // nothing to record: this stand-in is ballots and no comment store, so every id is votable
        // as far as it knows. Which comments exist is the schema's foreign key — see the contract's
        // note on UnknownComment.
    }

    @Test
    @DisplayName("a ballot cast in a transaction that rolls back is taken back with it")
    void a_ballot_rolls_back_with_the_database() {
        votes.cast("rolled-back", "first-voter", VoteDirection.UP);

        assertThrows(IllegalStateException.class, () -> database.inTransaction(() -> {
            votes.cast("rolled-back", "second-voter", VoteDirection.UP);
            votes.retract("rolled-back", "first-voter");
            throw new IllegalStateException("the transaction breaks after the write");
        }));

        assertEquals(Optional.of(VoteDirection.UP), votes.voteOf("rolled-back", "first-voter"));
        assertEquals(Optional.empty(), votes.voteOf("rolled-back", "second-voter"));
        assertEquals(1, votes.scoreOf("rolled-back"));
    }
}
