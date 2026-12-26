package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.fake;

import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Memes' tags, in a table of memes' database, for the same reason as {@link TableContentIndex}. */
public final class TableTags implements TagRepository {

    private final InMemoryTable<String, Set<Tag>> tagsByMeme;

    public TableTags(FakeTransactions database) {
        this.tagsByMeme = new InMemoryTable<>(database);
    }

    @Override
    public void replaceTags(String memeId, Set<Tag> tags) {
        tagsByMeme.put(memeId, Set.copyOf(tags));
    }

    @Override
    public Set<Tag> tagsOf(String memeId) {
        return tagsByMeme.find(memeId).orElse(Set.of());
    }

    @Override
    public Set<String> memesTagged(Tag tag) {
        Set<String> tagged = new TreeSet<>();
        for (Map.Entry<String, Set<Tag>> entry : tagsByMeme.snapshot().entrySet()) {
            if (entry.getValue().contains(tag)) {
                tagged.add(entry.getKey());
            }
        }
        return tagged;
    }

    @Override
    public void removeMeme(String memeId) {
        if (tagsByMeme.find(memeId).isPresent()) {
            tagsByMeme.remove(memeId);
        }
    }
}
