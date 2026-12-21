package com.jrobertgardzinski.memes.application;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.orchestration.CastVote;
import com.jrobertgardzinski.memes.orchestration.RankMemes;
import com.jrobertgardzinski.memes.orchestration.ShowMemeScores;
import com.jrobertgardzinski.memes.orchestration.ShowMemeVote;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.voting.VoteDirection;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;

/** The bridge for votes: casting one, a meme's tally, the hot page, and the scores of a named set. */
public final class VoteService {

    private final OrchestrationRunner runner;
    private final CastVote castVote;
    private final ShowMemeVote showMemeVote;
    private final RankMemes rankMemes;
    private final ShowMemeScores showMemeScores;

    public VoteService(OrchestrationRunner runner, CastVote castVote, ShowMemeVote showMemeVote,
                       RankMemes rankMemes, ShowMemeScores showMemeScores) {
        this.runner = runner;
        this.castVote = castVote;
        this.showMemeVote = showMemeVote;
        this.rankMemes = rankMemes;
        this.showMemeScores = showMemeScores;
    }

    /** @param direction the voter's word: up or down, in any case; anything else, or nothing, is refused by name */
    public CastVote.Result vote(String memeId, UserId voter, Optional<String> direction) {
        return runner.run(
                castVote,
                new CastVote.Input(
                        memeId,
                        voter,
                        () -> direction
                                .map(word -> VoteDirection.valueOf(word.trim().toUpperCase(Locale.ROOT)))
                                .orElseThrow(IllegalArgumentException::new)));
    }

    public ShowMemeVote.Result tally(String memeId, Optional<UserId> viewer) {
        return runner.run(
                showMemeVote,
                new ShowMemeVote.Input(
                        memeId,
                        viewer));
    }

    public RankMemes.Result hot() {
        return runner.run(
                rankMemes,
                new RankMemes.Input());
    }

    public ShowMemeScores.Result scores(Collection<String> memeIds) {
        return runner.run(
                showMemeScores,
                new ShowMemeScores.Input(
                        memeIds));
    }
}
