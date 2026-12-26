package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.FakeMemeRepository;
import com.jrobertgardzinski.memes.domain.FakePurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.FakeVoteRepository;
import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.memes.usecase.DeleteMeme;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * This service's database, in memory: every port a scenario writes through keeps its rows in a
 * table of ONE engine, so a rollback takes all of them back together — the world the
 * {@code AllOrNothing} contracts break on request. The meme {@value #MEME} by {@link #ALICE} is
 * up, claimed, tagged and voted on before any test begins.
 */
final class MemesWorld {

    static final String MEME = "m1";
    static final UserId ALICE = UserId.random();
    static final UserId BOB = UserId.random();

    final FakeTransactions database = new FakeTransactions();
    final FakeMemeRepository memes = new FakeMemeRepository(database);
    final FakeVoteRepository votes = new FakeVoteRepository(database);
    final FakePurgePolicyOverride override = new FakePurgePolicyOverride(database);

    /** content hash → the meme that holds it. */
    private final InMemoryTable<String, String> claims = new InMemoryTable<>(database);
    private final InMemoryTable<String, Set<Tag>> tagRows = new InMemoryTable<>(database);
    private final InMemoryTable<String, Boolean> flagRows = new InMemoryTable<>(database);
    private final InMemoryOutbox<String> deletions =
            new InMemoryOutbox<>(database, new InMemoryBroker<>());

    final MemeContentIndex contentIndex = new MemeContentIndex() {
        @Override
        public String claim(byte[] data, String candidateId) {
            String hash = HexFormat.of().formatHex(data);
            return claims.find(hash).orElseGet(() -> {
                claims.put(hash, candidateId);
                return candidateId;
            });
        }

        @Override
        public void remove(String memeId) {
            claims.snapshot().forEach((hash, holder) -> {
                if (holder.equals(memeId)) {
                    claims.remove(hash);
                }
            });
        }
    };

    final TagRepository tags = new TagRepository() {
        @Override
        public void replaceTags(String memeId, Set<Tag> newTags) {
            tagRows.put(memeId, Set.copyOf(newTags));
        }

        @Override
        public Set<Tag> tagsOf(String memeId) {
            return tagRows.find(memeId).orElse(Set.of());
        }

        @Override
        public Set<String> memesTagged(Tag tag) {
            return tagRows.snapshot().entrySet().stream()
                    .filter(row -> row.getValue().contains(tag))
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
        }

        @Override
        public void removeMeme(String memeId) {
            tagRows.remove(memeId);
        }
    };

    final ContentFlags flags = new ContentFlags() {
        @Override
        public void setNsfw(String memeId, boolean nsfw) {
            flagRows.put(memeId, nsfw);
        }

        @Override
        public boolean isNsfw(String memeId) {
            return flagRows.find(memeId).orElse(false);
        }

        @Override
        public Set<String> nsfwIds() {
            return flagRows.snapshot().entrySet().stream()
                    .filter(Map.Entry::getValue)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
        }
    };

    final MemeEvents events = deletions::append;

    MemesWorld() {
        memes.posted(MEME, ALICE);
        contentIndex.claim(new byte[]{1}, MEME);
        tags.replaceTags(MEME, Set.of(Tag.of("cats")));
        votes.cast(MEME, BOB.toString(), com.jrobertgardzinski.voting.VoteDirection.UP);
    }

    DeleteMeme deleteMeme() {
        return new DeleteMeme(memes, votes, contentIndex, tags, events);
    }

    /** Everything a scenario of this service can change, as values that compare. */
    Object state() {
        return List.of(
                memes.allIds().stream().map(memes::findMetadata).toList(),
                votes.allScores(),
                claims.snapshot(),
                tagRows.snapshot(),
                flagRows.snapshot(),
                deletions.sent(),
                override.current());
    }
}
