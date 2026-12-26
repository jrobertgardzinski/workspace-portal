package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.deletion.MemeDeleted;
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
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.fake.TableContentIndex;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.fake.TableTags;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.ContentHidden;
import com.jrobertgardzinski.purge.PurgeRule;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Consumer;

/** The memes BC: production's classes on fake ports. */
public class Memes extends ContentService {
    public static final String NAME = "memes";

    private final FakeMemeRepository repository;
    private final MemesClosureParticipant accountDeletion;
    private final TakeMemeDown takeMemeDown;

    public Memes(Process process, Consumer<Object> publish) {
        super(process);
        var database = process.database;
        repository = new FakeMemeRepository(database);
        var votes = new FakeVoteRepository(database);
        var index = new TableContentIndex(database);
        var tags = new TableTags(database);
        MemeEvents events = memeId -> publish.accept(MemeDeleted.of(memeId).orElseThrow());
        accountDeletion = new MemesClosureParticipant(
                new MarkUserContentForErasure(repository, Clock.systemUTC()),
                new RestoreUserContent(repository),
                new PurgeUserContent(repository, repository, votes, index, tags, events,
                        new FakePurgePolicyOverride(database), new PurgeRule.Delete()),
                (sagaId, leaver, howMany) -> publish.accept(new ContentHidden(UUID.fromString(sagaId), leaver, NAME)),
                Observations.silent(), database);
        takeMemeDown = new TakeMemeDown(repository, new DeleteMeme(repository, votes, index, tags, events));
    }

    @Override
    public void post(UserId author) {
        publish(author);
    }

    public Meme publish(UserId author) {
        String memeId = UUID.randomUUID().toString();
        repository.posted(memeId, author);
        return new Meme(memeId);
    }

    public void deleteMeme(Meme meme, UserId author) {
        new OrchestrationRunner(process.database).run(takeMemeDown, new TakeMemeDown.Input(meme.id(), author, false));
    }

    @Override
    public void on(ClosureCommand command) {
        accountDeletion.handle(command);
    }

    public boolean has(Meme meme) {
        return repository.find(meme.id()).isPresent();
    }

    @Override
    public boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    public boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }
}
