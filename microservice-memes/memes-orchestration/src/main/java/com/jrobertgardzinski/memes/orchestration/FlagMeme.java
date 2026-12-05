package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.orchestration.AllOrNothing;

/**
 * Flag (or unflag) a meme as NSFW. Unlike deletion — where the author may act on their own work —
 * the safe-for-work judgement belongs to moderators alone: an author self-labelling is fine
 * editorially but useless as a guarantee, so the gallery only trusts the moderator's flag. The
 * boundary decides who is a moderator (from the roles microservice-security reports).
 *
 * <p>All or nothing: the meme is asked about and flagged in one transaction, so a flag cannot be
 * left behind on a meme that was taken down in between.
 */
public final class FlagMeme extends AllOrNothing<FlagMeme.Input, FlagMeme.Result> {

    public enum Result { FLAGGED, NOT_A_MODERATOR, NO_SUCH_MEME }

    /** @param nsfw the flag as the moderator stated it; a body that stated nothing never gets here */
    public record Input(String memeId, boolean nsfw, boolean callerIsModerator) {
    }

    private final MemeRepository memes;
    private final ContentFlags flags;

    public FlagMeme(MemeRepository memes, ContentFlags flags) {
        this.memes = memes;
        this.flags = flags;
    }

    @Override
    protected Result execute(Input input) {
        if (!input.callerIsModerator()) {
            return Result.NOT_A_MODERATOR;
        }
        // exists(), not find(): flagging asks about the ROW. find() would pull the whole image out
        // of object storage to throw it away, and would refuse to flag a meme whose bytes went
        // missing — moderation must reach exactly the memes the gallery lists.
        if (!memes.exists(input.memeId())) {
            return Result.NO_SUCH_MEME;
        }
        flags.setNsfw(input.memeId(), input.nsfw());
        return Result.FLAGGED;
    }
}
