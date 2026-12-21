package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.config.TagLimits;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The author curates their meme's tags: the whole set is replaced in one move (no append drift),
 * capped by {@link TagLimits}. Only the meme's author tags it — a tag says what the WORK is
 * about, and the uploader owns that; anyone else is refused.
 *
 * <p>All or nothing: who the author is and the new set are read and written in one transaction,
 * so a curation cannot land on a meme whose author changed (an anonymised leaver's) or that went.
 */
public final class TagMeme extends AllOrNothing<TagMeme.Input, TagMeme.Result> {

    /**
     * @param caller who curates: an id, not an address. An address moves and is handed on to
     *               whoever registers it next, so authorising a curation by one would refuse a
     *               renamed author their own meme and let the address's next owner rewrite it.
     * @param tags   the tags as the caller spelt them, or nothing when no list was sent; read only once
     *               the caller has been found to be the author: a stranger is told NOT_THE_AUTHOR
     *               whatever they sent
     */
    public record Input(String memeId, UserId caller, Optional<Supplier<List<Tag>>> tags) {
    }

    public sealed interface Result {

        record Tagged(Set<Tag> tags) implements Result {
        }

        /** No list was sent: an empty one clears the tags, and this is not that. */
        record MissingTags() implements Result {
        }

        record NoSuchMeme() implements Result {
        }

        record NotTheAuthor() implements Result {
        }

        record TooManyTags() implements Result {
        }

        /** One of the tags is not a legal {@link Tag}; {@code why} is the tag's own complaint. */
        record InvalidTag(String why) implements Result {
        }
    }

    private final MemeRepository memes;
    private final TagRepository tags;
    private final TagLimits limits;

    public TagMeme(MemeRepository memes, TagRepository tags, TagLimits limits) {
        this.memes = memes;
        this.tags = tags;
        this.limits = limits;
    }

    @Override
    protected Result execute(Input input) {
        if (input.tags().isEmpty()) {
            return new Result.MissingTags();
        }
        // findMetadata(), not find(): tagging needs to know who the author is, not what the picture
        // looks like — and a meme whose bytes are missing from the active store must still be
        // curatable by its owner
        var meme = memes.findMetadata(input.memeId());
        if (meme.isEmpty()) {
            return new Result.NoSuchMeme();
        }
        if (!meme.get().isOwnedBy(input.caller())) {
            return new Result.NotTheAuthor();
        }
        Set<Tag> parsed;
        try {
            parsed = new LinkedHashSet<>(input.tags().get().get());
        } catch (IllegalArgumentException illegalTag) {
            return new Result.InvalidTag(illegalTag.getMessage());
        }
        if (parsed.size() > limits.maxPerMeme()) {
            return new Result.TooManyTags();
        }
        tags.replaceTags(input.memeId(), parsed);
        return new Result.Tagged(parsed);
    }
}
