package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.voting.VoteDirection;
import org.junit.jupiter.api.Nested;

import java.util.Optional;

import static com.jrobertgardzinski.comments.orchestration.CommentsWorld.ALICE;
import static com.jrobertgardzinski.comments.orchestration.CommentsWorld.COMMENT;
import static com.jrobertgardzinski.comments.orchestration.CommentsWorld.MEME;

/**
 * Every write of this service is all or nothing: broken just before its commit it leaves the
 * comments, their votes and the moderation flags as they were and announces nothing; run cleanly it
 * commits once. One world per test, built fresh by JUnit.
 */
class AllOrNothingScenariosContractTest {

    private abstract static class OnCommentsWorld<I, O> extends AllOrNothingContract<I, O> {

        final CommentsWorld world = new CommentsWorld();

        @Override
        protected FakeTransactions transactions() {
            return world.database;
        }

        @Override
        protected Object state() {
            return world.state();
        }
    }

    /** The voter's previous ballot and the next one are one transaction. */
    @Nested
    class VoteOnCommentContractTest extends OnCommentsWorld<VoteOnComment.Input, VoteOnComment.Result> {

        @Override
        protected AllOrNothing<VoteOnComment.Input, VoteOnComment.Result> orchestration() {
            return new VoteOnComment(world.comments, world.votes);
        }

        @Override
        protected VoteOnComment.Input input() {
            return new VoteOnComment.Input(MEME, COMMENT, ALICE, () -> VoteDirection.DOWN);
        }
    }

    /** The comment's votes, the comment itself and the announcement go together. */
    @Nested
    class DeleteCommentContractTest extends OnCommentsWorld<DeleteComment.Input, DeleteComment.Result> {

        @Override
        protected AllOrNothing<DeleteComment.Input, DeleteComment.Result> orchestration() {
            return new DeleteComment(world.comments, world.votes, world.events);
        }

        @Override
        protected DeleteComment.Input input() {
            return new DeleteComment.Input(MEME, COMMENT, ALICE, false);
        }
    }

    /** The comment is found under its thread and flagged in one transaction. */
    @Nested
    class HideCommentContractTest extends OnCommentsWorld<HideComment.Input, HideComment.Result> {

        @Override
        protected AllOrNothing<HideComment.Input, HideComment.Result> orchestration() {
            return new HideComment(world.comments, world.moderation);
        }

        @Override
        protected HideComment.Input input() {
            return new HideComment.Input(MEME, COMMENT, Optional.of(true), true);
        }
    }
}
