package com.jrobertgardzinski.memes.application;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.orchestration.ShowMemeTags;
import com.jrobertgardzinski.memes.orchestration.TagMeme;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/** The bridge for tags: the author curating them, and everyone reading them. */
public final class TagService {

    private final OrchestrationRunner runner;
    private final TagMeme tagMeme;
    private final ShowMemeTags showMemeTags;

    public TagService(OrchestrationRunner runner, TagMeme tagMeme, ShowMemeTags showMemeTags) {
        this.runner = runner;
        this.tagMeme = tagMeme;
        this.showMemeTags = showMemeTags;
    }

    /** @param tags the tags as the caller spelt them, when they sent any list; one that is not a legal tag is refused by name */
    public TagMeme.Result tag(String memeId, UserId caller, Optional<List<String>> tags) {
        return runner.run(
                tagMeme,
                new TagMeme.Input(
                        memeId,
                        caller,
                        tags.map(TagService::candidates)));
    }

    public ShowMemeTags.Result tags(String memeId) {
        return runner.run(
                showMemeTags,
                new ShowMemeTags.Input(
                        memeId));
    }

    /** Read when the scenario asks for them, and not before: that is when an illegal one is refused. */
    private static Supplier<List<Tag>> candidates(List<String> tags) {
        return () -> tags.stream().map(Tag::of).toList();
    }
}
