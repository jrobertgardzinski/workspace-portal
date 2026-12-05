package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.orchestration.ReadOnly;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * One page of the gallery, newest first — the public wall, or the wall narrowed to the memes
 * carrying one tag (and only memes that still exist), in the same order. Paged, not "all": the
 * caller says where to start and how many rows it can take, and the store never has to materialise
 * a gallery that has outgrown the screen. Every tile says whether a moderator flagged it NSFW, so
 * the wall knows what to blur.
 *
 * <p>Read only, and one transaction: the page and its flags are read from one snapshot, so a tile
 * cannot come back unblurred because its flag landed between the two reads.
 */
public final class ShowGallery extends ReadOnly<ShowGallery.Input, ShowGallery.Result> {

    /**
     * @param tag the tag the caller narrows the wall to, read here: empty for the whole wall, and a
     *            word that is not a legal {@link Tag} is refused by name
     */
    public record Input(Supplier<Optional<Tag>> tag, long offset, int limit) {
    }

    public record Tile(String memeId, boolean nsfw) {
    }

    public sealed interface Result {

        record Page(List<Tile> tiles) implements Result {
        }

        record InvalidTag() implements Result {
        }
    }

    private final MemeRepository memes;
    private final TagRepository tags;
    private final ContentFlags flags;

    public ShowGallery(MemeRepository memes, TagRepository tags, ContentFlags flags) {
        this.memes = memes;
        this.tags = tags;
        this.flags = flags;
    }

    @Override
    protected Result execute(Input input) {
        Optional<Tag> tag;
        try {
            tag = input.tag().get();
        } catch (IllegalArgumentException illegalTag) {
            return new Result.InvalidTag();
        }
        List<String> ids = tag.map(t -> tagged(t, input.offset(), input.limit()))
                .orElseGet(() -> memes.allIds(input.offset(), input.limit()));
        Set<String> nsfw = flags.nsfwIds();
        return new Result.Page(ids.stream().map(id -> new Tile(id, nsfw.contains(id))).toList());
    }

    private List<String> tagged(Tag tag, long offset, int limit) {
        Set<String> tagged = tags.memesTagged(tag);
        // still a full listing intersected in memory (the tag index and the gallery live in
        // different tables); the page bound at least keeps the RESPONSE from growing without end
        return memes.allIds().stream().filter(tagged::contains)
                .skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList();
    }
}
