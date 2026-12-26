package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.purge.PurgeRule;
import com.jrobertgardzinski.voting.VoteDirection;
import org.junit.jupiter.api.Nested;

import java.util.List;
import java.util.Optional;

import static com.jrobertgardzinski.memes.orchestration.MemesWorld.ALICE;
import static com.jrobertgardzinski.memes.orchestration.MemesWorld.MEME;

/**
 * Every write of this service is all or nothing: broken just before its commit it leaves the
 * memes, votes, claims, tags, flags, the deletion outbox and the dial as they were; run cleanly it
 * commits once. One world per test, built fresh by JUnit.
 */
class AllOrNothingScenariosContractTest {

    private abstract static class OnMemesWorld<I, O> extends AllOrNothingContract<I, O> {

        final MemesWorld world = new MemesWorld();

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
    class CastVoteContractTest extends OnMemesWorld<CastVote.Input, CastVote.Result> {

        @Override
        protected AllOrNothing<CastVote.Input, CastVote.Result> orchestration() {
            return new CastVote(world.memes, world.votes);
        }

        @Override
        protected CastVote.Input input() {
            return new CastVote.Input(MEME, ALICE, () -> VoteDirection.DOWN);
        }
    }

    /** A flag cannot land on a meme that went between the question and the write. */
    @Nested
    class FlagMemeContractTest extends OnMemesWorld<FlagMeme.Input, FlagMeme.Result> {

        @Override
        protected AllOrNothing<FlagMeme.Input, FlagMeme.Result> orchestration() {
            return new FlagMeme(world.memes, world.flags);
        }

        @Override
        protected FlagMeme.Input input() {
            return new FlagMeme.Input(MEME, Optional.of(true), true);
        }
    }

    /** Who the author is and the new set are read and written in one transaction. */
    @Nested
    class TagMemeContractTest extends OnMemesWorld<TagMeme.Input, TagMeme.Result> {

        @Override
        protected AllOrNothing<TagMeme.Input, TagMeme.Result> orchestration() {
            return new TagMeme(world.memes, world.tags, new com.jrobertgardzinski.memes.config.TagLimits(8));
        }

        @Override
        protected TagMeme.Input input() {
            return new TagMeme.Input(MEME, ALICE, Optional.of(() -> List.of(Tag.of("dogs"))));
        }
    }

    /**
     * The teardown: votes, claim, tags, the row and the MEME_DELETED announcement go together or
     * not at all — and the permission it was granted on is read in the same transaction.
     */
    @Nested
    class TakeMemeDownContractTest extends OnMemesWorld<TakeMemeDown.Input, TakeMemeDown.Result> {

        @Override
        protected AllOrNothing<TakeMemeDown.Input, TakeMemeDown.Result> orchestration() {
            return new TakeMemeDown(world.memes, world.deleteMeme());
        }

        @Override
        protected TakeMemeDown.Input input() {
            return new TakeMemeDown.Input(MEME, ALICE, false);
        }
    }

    /** The override and its audit trail are one write. */
    @Nested
    class SetPurgePolicyContractTest extends OnMemesWorld<SetPurgePolicy.Input, SetPurgePolicy.Result> {

        @Override
        protected AllOrNothing<SetPurgePolicy.Input, SetPurgePolicy.Result> orchestration() {
            return new SetPurgePolicy(world.override);
        }

        @Override
        protected SetPurgePolicy.Input input() {
            return new SetPurgePolicy.Input(() -> Optional.of(new PurgeRule.AnonymizeAuthor()), "root", true);
        }
    }

    /** The clearing and its audit trail are one write. */
    @Nested
    class ClearPurgePolicyContractTest extends OnMemesWorld<ClearPurgePolicy.Input, ClearPurgePolicy.Result> {

        ClearPurgePolicyContractTest() {
            world.override.set(new PurgeRule.AnonymizeAuthor(), "root");   // something to clear
        }

        @Override
        protected AllOrNothing<ClearPurgePolicy.Input, ClearPurgePolicy.Result> orchestration() {
            return new ClearPurgePolicy(world.override, new PurgeRule.Delete());
        }

        @Override
        protected ClearPurgePolicy.Input input() {
            return new ClearPurgePolicy.Input("root", true);
        }
    }
}
