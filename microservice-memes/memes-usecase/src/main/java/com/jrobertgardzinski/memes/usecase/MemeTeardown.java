package com.jrobertgardzinski.memes.usecase;

import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.domain.VoteRepository;

/**
 * Everything that goes when a meme goes, and the announcement that it went: one list, for a meme
 * deleted on its own and for one that leaves with its author's account. Which meme goes, and whether
 * it may, is the caller's to decide. It asks nothing, so it reaches a hidden meme too.
 */
final class MemeTeardown {

    private final MemeRepository memes;
    private final VoteRepository votes;
    private final MemeContentIndex contentIndex;
    private final TagRepository tags;
    private final MemeEvents memeEvents;

    MemeTeardown(MemeRepository memes, VoteRepository votes, MemeContentIndex contentIndex,
                 TagRepository tags, MemeEvents memeEvents) {
        this.memes = memes;
        this.votes = votes;
        this.contentIndex = contentIndex;
        this.tags = tags;
        this.memeEvents = memeEvents;
    }

    void execute(String memeId) {
        votes.purgeMeme(memeId);
        contentIndex.remove(memeId);
        tags.removeMeme(memeId);
        memes.deleteById(memeId);
        memeEvents.memeDeleted(memeId);
    }
}
