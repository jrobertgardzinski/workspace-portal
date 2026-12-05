package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.VoteRepository;
import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.voting.VoteTally;
import com.jrobertgardzinski.voting.Voting;

import java.util.Optional;

/**
 * Shows a meme's vote tally through a viewer's eyes (the voting library renders each viewer their
 * own choice, so the UI can press the right arrow).
 */
public final class ShowMemeVote extends ReadOnly<ShowMemeVote.Input, ShowMemeVote.Result> {

    /** @param viewer who looks, if anybody signed in; their ballot is keyed by the id's wire form */
    public record Input(String memeId, Optional<UserId> viewer) {
    }

    public sealed interface Result {

        record Tallied(VoteTally tally) implements Result {
        }

        record NoSuchMeme() implements Result {
        }
    }

    private final MemeRepository memeRepository;
    private final Voting voting;

    public ShowMemeVote(MemeRepository memeRepository, VoteRepository voteRepository) {
        this.memeRepository = memeRepository;
        this.voting = new Voting(voteRepository);
    }

    @Override
    protected Result execute(Input input) {
        // exists(), not find(): the tally is about the row. find() made the anonymous
        // GET /memes/{id}/votes download the whole image from object storage to return a number,
        // and answered 404 for a meme whose bytes are missing from the active store.
        if (!memeRepository.exists(input.memeId())) {
            return new Result.NoSuchMeme();
        }
        return new Result.Tallied(voting.tally(input.memeId(), input.viewer().map(UserId::toString)));
    }
}
