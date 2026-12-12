package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.closure.ClosureConfirmations;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.closure.MemesClosureParticipant;
import com.jrobertgardzinski.memes.domain.FakeMemeRepository;
import com.jrobertgardzinski.memes.domain.FakePurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.FakeVoteRepository;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.orchestration.TakeMemeDown;
import com.jrobertgardzinski.memes.usecase.DeleteMeme;
import com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure;
import com.jrobertgardzinski.memes.usecase.PurgeUserContent;
import com.jrobertgardzinski.memes.usecase.RestoreUserContent;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.purge.PurgeRule;
import com.jrobertgardzinski.voting.VoteDirection;

import java.time.Clock;
import java.util.Optional;

/**
 * Memes' share of a closure: the rows, the ballots, the use cases that hide, destroy and restore a
 * leaver's memes, and memes' own side of the saga. What memes says — a meme is gone, a share is
 * hidden — goes into an outbox in memes' database.
 */
public final class MemesPart {

    private final FakeTransactions database;
    private final FakeMemeRepository rows;
    private final FakeVoteRepository votes;
    private final InMemoryOutbox<Wire.Post> outbox;
    private final MarkUserContentForErasure hide;
    private final PurgeUserContent destroy;
    private final RestoreUserContent restore;
    private final TableContentIndex contentIndex;
    private final TableTags tags;
    private final MemeEvents events;

    MemesPart(FakeTransactions database, Clock clock, Broker<Wire.Post> topics) {
        this.database = database;
        this.rows = new FakeMemeRepository(database);
        this.votes = new FakeVoteRepository(database);
        this.outbox = new InMemoryOutbox<>(database, topics);
        this.hide = new MarkUserContentForErasure(rows, clock);
        this.contentIndex = new TableContentIndex(database);
        this.tags = new TableTags(database);
        this.events = memeId -> outbox.append(new Wire.Post(Wire.MEMES_EVENTS, memeId, new Message.MemeDeleted(memeId)));
        this.destroy = new PurgeUserContent(rows, rows, votes, contentIndex, tags, events,
                new FakePurgePolicyOverride(database), new PurgeRule.Delete());
        this.restore = new RestoreUserContent(rows);
    }

    /** Marks every meme of the leaver, so it leaves the gallery but not the database. */
    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    /** Destroys what was marked, and the leaver's ballots. An owner's closure keeps nothing. */
    public void destroy(UserId leaver) {
        destroy.execute(leaver, Optional.of(new PurgeRule.Delete()));
    }

    /**
     * Memes' side of the saga, as deployed: each step in a transaction of memes' database, the
     * confirmation of a hidden share written into the outbox inside the transaction that hid it.
     */
    public MemesClosureParticipant closureParticipant() {
        ClosureConfirmations confirmations = (sagaId, leaver, reserved) -> outbox.append(new Wire.Post(
                Wire.MEMES_EVENTS, sagaId, new Message.Confirmation(sagaId, leaver.toString(), reserved)));
        return new MemesClosureParticipant(hide, restore, destroy, confirmations, Observations.silent(), database);
    }

    /** The author taking a meme down: the product's scenario, as the gallery's endpoint runs it. */
    public TakeMemeDown takeMemeDown() {
        return new TakeMemeDown(rows, new DeleteMeme(rows, votes, contentIndex, tags, events));
    }

    void posted(String memeId, UserId author) {
        rows.posted(memeId, author);
    }

    void upvoted(String memeId, UserId voter) {
        votes.cast(memeId, voter.toString(), VoteDirection.UP);
    }

    public FakeMemeRepository rows() {
        return rows;
    }

    FakeVoteRepository votes() {
        return votes;
    }
}
