package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.MemeMetadata;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.usecase.DeleteMeme;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.util.Optional;

/**
 * Take a meme down: its author may remove their own, a MODERATOR may remove anyone's. Who asks is
 * decided here; the teardown itself is {@link DeleteMeme}'s.
 *
 * <p>All or nothing, and that is two promises. The teardown's: votes, content-index claim, tags,
 * the row and the {@code MEME_DELETED} announcement commit together or not at all, so a crash
 * mid-teardown cannot leave a half-deleted meme (votes gone, row still served), and the comment
 * service hears of exactly the deletions that happened. The bytes in a filesystem or S3 store go
 * after the commit, which the store adapters see to. And the permission's: until 2026-12-05 the
 * boundary read the meme in one call and deleted it in another, so the author it had checked was
 * not necessarily the author of what it deleted; now the check and the delete are one transaction.
 */
public final class TakeMemeDown extends AllOrNothing<TakeMemeDown.Input, TakeMemeDown.Result> {

    /** Who took it down, as the answer reports it. */
    public enum By { AUTHOR, MODERATOR }

    /** @param callerIsModerator a MODERATOR or an ADMIN, as the boundary read the caller's roles */
    public record Input(String memeId, UserId caller, boolean callerIsModerator) {
    }

    public sealed interface Result {

        record TakenDown(By by) implements Result {
        }

        record NoSuchMeme() implements Result {
        }

        /** Neither the author nor a moderator: nothing was touched. */
        record NotYours() implements Result {
        }
    }

    private final MemeRepository memes;
    private final DeleteMeme deleteMeme;

    public TakeMemeDown(MemeRepository memes, DeleteMeme deleteMeme) {
        this.memes = memes;
        this.deleteMeme = deleteMeme;
    }

    @Override
    protected Result execute(Input input) {
        // findMetadata(), not find(): the question is whose meme it is, never what it looks like,
        // and a meme whose bytes are missing must still be removable by its author
        Optional<MemeMetadata> meme = memes.findMetadata(input.memeId());
        if (meme.isEmpty()) {
            return new Result.NoSuchMeme();
        }
        boolean own = meme.get().isOwnedBy(input.caller());
        if (!input.callerIsModerator() && !own) {
            return new Result.NotYours();
        }
        if (deleteMeme.execute(input.memeId()).status() == DeleteMeme.Status.NO_SUCH_MEME) {
            return new Result.NoSuchMeme();
        }
        return new Result.TakenDown(input.callerIsModerator() && !own ? By.MODERATOR : By.AUTHOR);
    }
}
