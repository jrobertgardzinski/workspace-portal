package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.FakeMemeRepository;
import com.jrobertgardzinski.memes.domain.FakePurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.FakeVoteRepository;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.usecase.DeleteMeme;
import com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure;
import com.jrobertgardzinski.memes.usecase.PurgeUserContent;
import com.jrobertgardzinski.memes.usecase.RestoreUserContent;
import com.jrobertgardzinski.portal.lab.world.TableContentIndex;
import com.jrobertgardzinski.portal.lab.world.TableTags;
import com.jrobertgardzinski.purge.PurgeRule;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** The memes BC: the real use cases on fake ports. */
public class Memes extends ContentService {
    private final FakeMemeRepository repository;
    private final MarkUserContentForErasure hide;
    private final RestoreUserContent restore;
    private final PurgeUserContent destroy;
    private final DeleteMeme deleteMeme;

    public Memes(Process process, Consumer<Object> publish) {
        super(process);
        var database = process.database;
        repository = new FakeMemeRepository(database);
        hide = new MarkUserContentForErasure(repository, Clock.systemUTC());
        restore = new RestoreUserContent(repository);
        var votes = new FakeVoteRepository(database);
        var index = new TableContentIndex(database);
        var tags = new TableTags(database);
        MemeEvents events = memeId -> publish.accept(MemeDeleted.of(memeId).orElseThrow());
        destroy = new PurgeUserContent(repository, repository, votes, index, tags, events,
                new FakePurgePolicyOverride(database), new PurgeRule.Delete());
        deleteMeme = new DeleteMeme(repository, votes, index, tags, events);
    }

    @Override
    public void post(UserId author) {
        publish(author);
    }

    public String publish(UserId author) {
        String memeId = UUID.randomUUID().toString();
        repository.posted(memeId, author);
        return memeId;
    }

    public void deleteMeme(String memeId) {
        process.inTransaction(() -> deleteMeme.execute(memeId));
    }

    public boolean has(String memeId) {
        return repository.find(memeId).isPresent();
    }

    @Override
    public boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    public boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }

    @Override
    protected void hiding(UserId leaver) {
        hide.execute(leaver);
    }

    @Override
    protected void restoring(UserId leaver) {
        restore.execute(leaver);
    }

    @Override
    protected void destroying(UserId leaver) {
        destroy.execute(leaver, Optional.empty());
    }
}
