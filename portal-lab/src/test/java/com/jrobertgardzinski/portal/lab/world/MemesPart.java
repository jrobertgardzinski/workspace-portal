package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.FakeMemeRepository;
import com.jrobertgardzinski.memes.domain.FakePurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.FakeVoteRepository;
import com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure;
import com.jrobertgardzinski.memes.usecase.PurgeUserContent;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.purge.PurgeRule;
import com.jrobertgardzinski.voting.VoteDirection;

import java.time.Clock;
import java.util.Optional;

/**
 * Memes' share of a closure: the rows, the ballots, and the use cases that hide and destroy a
 * leaver's memes. What memes announces (a meme is gone) goes into an outbox in memes' database.
 */
public final class MemesPart {

    private final FakeMemeRepository rows;
    private final FakeVoteRepository votes;
    private final MarkUserContentForErasure hide;
    private final PurgeUserContent destroy;

    MemesPart(FakeTransactions database, Clock clock, Broker<Message> broker) {
        this.rows = new FakeMemeRepository(database);
        this.votes = new FakeVoteRepository(database);
        InMemoryOutbox<Message> outbox = new InMemoryOutbox<>(database, broker);
        this.hide = new MarkUserContentForErasure(rows, clock);
        this.destroy = new PurgeUserContent(rows, rows, votes,
                new TableContentIndex(database), new TableTags(database),
                memeId -> outbox.append(new Message.MemeDeleted(memeId)),
                new FakePurgePolicyOverride(database), new PurgeRule.Delete());
    }

    /** Marks every meme of the leaver, so it leaves the gallery but not the database. */
    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    /** Destroys what was marked, and the leaver's ballots. An owner's closure keeps nothing. */
    public void destroy(UserId leaver) {
        destroy.execute(leaver, Optional.of(new PurgeRule.Delete()));
    }

    void posted(String memeId, UserId author) {
        rows.posted(memeId, author);
    }

    void upvoted(String memeId, UserId voter) {
        votes.cast(memeId, voter.toString(), VoteDirection.UP);
    }

    FakeMemeRepository rows() {
        return rows;
    }

    FakeVoteRepository votes() {
        return votes;
    }
}
