package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.VoteRepository;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.voting.VoteDirection;
import com.jrobertgardzinski.voting.VoteTally;
import com.jrobertgardzinski.voting.Voting;

import java.util.function.Supplier;

/**
 * Casts a voter's vote on a meme — the toggle semantics come from the voting library; this scenario
 * only anchors them to an existing meme, and answers with the meme's new tally.
 *
 * <p>All or nothing: the question "is there such a meme" and the ballot it allows are one
 * transaction, so a vote cannot land on a meme that went in between, and a toggle that reads the
 * voter's previous ballot and writes the next one cannot be split by a failure.
 */
public final class CastVote extends AllOrNothing<CastVote.Input, CastVote.Result> {

    private final MemeRepository memeRepository;
    private final Voting voting;

    public CastVote(MemeRepository memeRepository, VoteRepository voteRepository) {
        this.memeRepository = memeRepository;
        this.voting = new Voting(voteRepository);
    }

    /**
     * @param voter     who votes; the ballot is keyed by the id in its wire form
     * @param direction the voter's word, read here: a word that names no direction is refused by
     *                  name, before the meme is asked about
     */
    public record Input(String memeId, UserId voter, Supplier<VoteDirection> direction) {
    }

    public sealed interface Result {

        /** The ballot counted, and this is the meme's tally through the voter's eyes. */
        record Tallied(VoteTally tally) implements Result {
        }

        record NoSuchMeme() implements Result {
        }

        /** The direction was neither up nor down; nothing was read and nothing written. */
        record UnreadableDirection() implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        VoteDirection direction;
        try {
            direction = input.direction().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableDirection();
        }
        // exists(), not find(): a vote anchors to the ROW, so the image never has to leave the
        // store for it (find() would fetch the full PNG and drop it — on a public endpoint)
        if (!memeRepository.exists(input.memeId())) {
            return new Result.NoSuchMeme();
        }
        return new Result.Tallied(voting.toggle(input.memeId(), input.voter().toString(), direction));
    }
}
