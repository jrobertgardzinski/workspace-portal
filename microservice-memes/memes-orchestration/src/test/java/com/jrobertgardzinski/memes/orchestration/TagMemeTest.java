package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.config.TagLimits;
import com.jrobertgardzinski.memes.domain.Meme;
import com.jrobertgardzinski.memes.tags.Tag;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@Epic("Scenario")
@Feature("Tagging and search")
class TagMemeTest {

    private final Map<String, Meme> store = new HashMap<>();
    private final Map<String, Set<Tag>> tagIndex = new HashMap<>();

    private final MemeRepository memes = new MemeRepository() {
        public void save(Meme meme) {
            store.put(meme.id(), meme);
        }

        public Optional<Meme> find(String id) {
            return Optional.ofNullable(store.get(id));
        }

        public List<String> allIds() {
            return List.copyOf(store.keySet()).reversed();
        }

        public void deleteById(String memeId) {
            store.remove(memeId);
        }

        public void anonymise(String memeId) {
        }
    };

    private final TagRepository tags = new TagRepository() {
        public void replaceTags(String memeId, Set<Tag> newTags) {
            tagIndex.put(memeId, newTags);
        }

        public Set<Tag> tagsOf(String memeId) {
            return tagIndex.getOrDefault(memeId, Set.of());
        }

        public Set<String> memesTagged(Tag tag) {
            return tagIndex.entrySet().stream()
                    .filter(e -> e.getValue().contains(tag))
                    .map(Map.Entry::getKey)
                    .collect(java.util.stream.Collectors.toSet());
        }

        public void removeMeme(String memeId) {
            tagIndex.remove(memeId);
        }
    };

    private final TagMeme tagMeme = new TagMeme(memes, tags, new TagLimits(3));
    private final ContentFlags noFlags = new ContentFlags() {
        public void setNsfw(String memeId, boolean nsfw) {
        }

        public boolean isNsfw(String memeId) {
            return false;
        }

        public Set<String> nsfwIds() {
            return Set.of();
        }
    };
    private final ShowGallery gallery = new ShowGallery(memes, tags, noFlags);

    private static final UserId ALICE = UserId.of("11111111-1111-4111-8111-111111111111");
    private static final UserId MALLORY = UserId.of("22222222-2222-4222-8222-222222222222");

    private String meme(String id, UserId author) {
        memes.save(new Meme(id, author, "png", new byte[]{1}));
        return id;
    }

    @Test
    @DisplayName("the author curates the whole tag set in one move")
    void author_replaces_the_set() {
        meme("m1", ALICE);
        assertInstanceOf(TagMeme.Result.Tagged.class, tag("m1", ALICE, "Cats", "monday-mood"));
        assertEquals(Set.of(Tag.of("cats"), Tag.of("monday-mood")), tags.tagsOf("m1"));

        tag("m1", ALICE, "dogs");
        assertEquals(Set.of(Tag.of("dogs")), tags.tagsOf("m1"), "a replace, not an append");
    }

    @Test
    @DisplayName("only the uploader tags their meme; ghosts and spam are refused")
    void refusals() {
        meme("m1", ALICE);
        assertEquals(new TagMeme.Result.NotTheAuthor(), tag("m1", MALLORY, "cats"));
        assertEquals(new TagMeme.Result.NoSuchMeme(), tag("ghost", ALICE, "cats"));
        assertEquals(new TagMeme.Result.TooManyTags(), tag("m1", ALICE, "a1", "a2", "a3", "a4"));
        assertInstanceOf(TagMeme.Result.InvalidTag.class, tag("m1", ALICE, "not a tag!"));
        assertEquals(Set.of(), tags.tagsOf("m1"), "no refusal wrote anything");
    }

    @Test
    @DisplayName("a stranger is told NOT_THE_AUTHOR whatever they sent, an illegal tag included")
    void a_stranger_is_refused_before_the_tags_are_read() {
        meme("m1", ALICE);
        assertEquals(new TagMeme.Result.NotTheAuthor(), tag("m1", MALLORY, "not a tag!"));
    }

    @Test
    @DisplayName("search narrows the gallery to the tag, in gallery order, existing memes only")
    void search_by_tag() {
        meme("m1", ALICE);
        meme("m2", ALICE);
        meme("m3", ALICE);
        tag("m1", ALICE, "cats");
        tag("m3", ALICE, "cats", "dogs");

        assertEquals(memes.allIds().stream().filter(Set.of("m1", "m3")::contains).toList(),
                search("cats"), "the gallery's own order, narrowed");
        assertEquals(List.of("m3"), search("dogs"));
        assertEquals(List.of(), search("nobody"));
    }

    @Test
    @DisplayName("a word that is not a tag is refused by name, not searched for")
    void an_illegal_tag_is_not_searched() {
        assertEquals(new ShowGallery.Result.InvalidTag(), Direct.run(gallery,
                new ShowGallery.Input(() -> Optional.of(Tag.of("not a tag!")), 0, 50)));
    }

    private TagMeme.Result tag(String memeId, UserId caller, String... raw) {
        return Direct.run(tagMeme, new TagMeme.Input(memeId, caller,
                Optional.of(() -> java.util.Arrays.stream(raw).map(Tag::of).toList())));
    }

    private List<String> search(String tag) {
        ShowGallery.Result.Page page = (ShowGallery.Result.Page) Direct.run(gallery,
                new ShowGallery.Input(() -> Optional.of(Tag.of(tag)), 0, 50));
        return page.tiles().stream().map(ShowGallery.Tile::memeId).toList();
    }
}
