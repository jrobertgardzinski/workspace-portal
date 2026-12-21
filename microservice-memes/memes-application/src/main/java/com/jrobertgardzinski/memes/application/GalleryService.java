package com.jrobertgardzinski.memes.application;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.orchestration.FlagMeme;
import com.jrobertgardzinski.memes.orchestration.MakeThumbnail;
import com.jrobertgardzinski.memes.orchestration.PublishMeme;
import com.jrobertgardzinski.memes.orchestration.ServeMeme;
import com.jrobertgardzinski.memes.orchestration.ShowGallery;
import com.jrobertgardzinski.memes.orchestration.TakeMemeDown;
import com.jrobertgardzinski.memes.orchestration.ViewMeme;
import com.jrobertgardzinski.memes.tags.Tag;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;

import java.util.Optional;

/**
 * The bridge for the memes themselves: putting one up, the wall, one meme's facts and picture,
 * a moderator's flag, and taking one down. Words in; what comes back is what the scenario decided.
 *
 * <p>A scenario is not called, it is handed to the runner: the runner opens the transaction its
 * kind promises, and tells the metrics how it went.
 */
public final class GalleryService {

    private final OrchestrationRunner runner;
    private final PublishMeme publishMeme;
    private final ShowGallery showGallery;
    private final ViewMeme viewMeme;
    private final ServeMeme serveMeme;
    private final MakeThumbnail makeThumbnail;
    private final FlagMeme flagMeme;
    private final TakeMemeDown takeMemeDown;

    public GalleryService(OrchestrationRunner runner, PublishMeme publishMeme, ShowGallery showGallery,
                          ViewMeme viewMeme, ServeMeme serveMeme, MakeThumbnail makeThumbnail,
                          FlagMeme flagMeme, TakeMemeDown takeMemeDown) {
        this.runner = runner;
        this.publishMeme = publishMeme;
        this.showGallery = showGallery;
        this.viewMeme = viewMeme;
        this.serveMeme = serveMeme;
        this.makeThumbnail = makeThumbnail;
        this.flagMeme = flagMeme;
        this.takeMemeDown = takeMemeDown;
    }

    public PublishMeme.Result publish(byte[] rawImage, UserId uploader) {
        return runner.run(
                publishMeme,
                new PublishMeme.Input(
                        rawImage,
                        uploader));
    }

    /** @param tag the tag to narrow the wall to; none or blank for the whole wall */
    public ShowGallery.Result gallery(Optional<String> tag, long offset, int limit) {
        return runner.run(
                showGallery,
                new ShowGallery.Input(
                        () -> tag.filter(text -> !text.isBlank()).map(Tag::of),
                        offset,
                        limit));
    }

    public ViewMeme.Result view(String memeId, Optional<UserId> viewer) {
        return runner.run(
                viewMeme,
                new ViewMeme.Input(
                        memeId,
                        viewer));
    }

    public ServeMeme.Result picture(String memeId, boolean wantsWebp) {
        return runner.run(
                serveMeme,
                new ServeMeme.Input(
                        memeId,
                        wantsWebp));
    }

    public MakeThumbnail.Result thumbnail(String memeId) {
        return runner.run(
                makeThumbnail,
                new MakeThumbnail.Input(
                        memeId));
    }

    /** @param nsfw the flag as the moderator stated it, when they stated one */
    public FlagMeme.Result flag(String memeId, Optional<Boolean> nsfw, boolean callerIsModerator) {
        return runner.run(
                flagMeme,
                new FlagMeme.Input(
                        memeId,
                        nsfw,
                        callerIsModerator));
    }

    public TakeMemeDown.Result takeDown(String memeId, UserId caller, boolean callerIsModerator) {
        return runner.run(
                takeMemeDown,
                new TakeMemeDown.Input(
                        memeId,
                        caller,
                        callerIsModerator));
    }
}
