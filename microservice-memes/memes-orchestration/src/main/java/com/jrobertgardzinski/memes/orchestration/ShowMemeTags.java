package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.ReadOnly;

import java.util.Set;

/**
 * The tags a meme carries — everyone reads them. A meme the service does not have carries none,
 * and says so with an empty set rather than a refusal: the answer is about tags, not about memes.
 */
public final class ShowMemeTags extends ReadOnly<ShowMemeTags.Input, ShowMemeTags.Result> {

    public record Input(String memeId) {
    }

    public record Result(Set<Tag> tags) {
    }

    private final TagRepository tags;

    public ShowMemeTags(TagRepository tags) {
        this.tags = tags;
    }

    @Override
    protected Result execute(Input input) {
        return new Result(tags.tagsOf(input.memeId()));
    }
}
