package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.MemeMetadata;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.memes.usecase.ObjectStore;
import com.jrobertgardzinski.orchestration.ReadOnly;

import java.util.Optional;

/**
 * What is known ABOUT a meme: its id, its uploader, its format, whether it is the viewer's own and
 * whether a moderator flagged it NSFW. The picture is a separate read ({@link ServeMeme}) behind a
 * separate URL, so this scenario never touches the {@link ObjectStore} — the dialog's metadata
 * call stopped costing a full image transfer, and a meme whose bytes are missing from the active
 * store no longer answers "no such meme" to the very person who uploaded it.
 *
 * <p>The uploader's NAME is not here: it belongs to the identity service, and asking it is the
 * boundary's business, outside any transaction of this one.
 */
public final class ViewMeme extends ReadOnly<ViewMeme.Input, ViewMeme.Result> {

    /** @param viewer who looks, if anybody signed in: an anonymous viewer owns nothing */
    public record Input(String memeId, Optional<UserId> viewer) {
    }

    public sealed interface Result {

        record Seen(MemeMetadata meme, boolean own, boolean nsfw) implements Result {
        }

        record NoSuchMeme() implements Result {
        }
    }

    private final MemeRepository repository;
    private final ContentFlags flags;

    public ViewMeme(MemeRepository repository, ContentFlags flags) {
        this.repository = repository;
        this.flags = flags;
    }

    @Override
    protected Result execute(Input input) {
        return repository.findMetadata(input.memeId())
                .<Result>map(meme -> new Result.Seen(meme,
                        input.viewer().map(meme::isOwnedBy).orElse(false),
                        flags.isNsfw(input.memeId())))
                .orElseGet(Result.NoSuchMeme::new);
    }
}
