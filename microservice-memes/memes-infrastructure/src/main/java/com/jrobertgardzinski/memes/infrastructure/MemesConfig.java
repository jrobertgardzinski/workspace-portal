package com.jrobertgardzinski.memes.infrastructure;

import com.jrobertgardzinski.memes.application.ErasureBacklogService;
import com.jrobertgardzinski.memes.application.GalleryService;
import com.jrobertgardzinski.memes.application.PurgePolicyService;
import com.jrobertgardzinski.memes.application.TagService;
import com.jrobertgardzinski.memes.application.VoteService;
import com.jrobertgardzinski.memes.config.ErasureTolerance;
import com.jrobertgardzinski.memes.config.ImageLimits;
import com.jrobertgardzinski.memes.config.RateLimit;
import com.jrobertgardzinski.memes.config.TagLimits;
import com.jrobertgardzinski.memes.config.ThumbnailSize;
import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.memes.domain.MemeErasure;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.domain.Observation;
import com.jrobertgardzinski.memes.domain.PurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.domain.VoteRepository;
import com.jrobertgardzinski.memes.image.WebImageOptimizer;
import com.jrobertgardzinski.memes.orchestration.CastVote;
import com.jrobertgardzinski.memes.orchestration.ClearPurgePolicy;
import com.jrobertgardzinski.memes.orchestration.FlagMeme;
import com.jrobertgardzinski.memes.orchestration.MakeThumbnail;
import com.jrobertgardzinski.memes.orchestration.PublishMeme;
import com.jrobertgardzinski.memes.orchestration.RankMemes;
import com.jrobertgardzinski.memes.orchestration.ServeMeme;
import com.jrobertgardzinski.memes.orchestration.SetPurgePolicy;
import com.jrobertgardzinski.memes.orchestration.ShowGallery;
import com.jrobertgardzinski.memes.orchestration.ShowMemeScores;
import com.jrobertgardzinski.memes.orchestration.ShowMemeTags;
import com.jrobertgardzinski.memes.orchestration.ShowMemeVote;
import com.jrobertgardzinski.memes.orchestration.ShowPurgePolicy;
import com.jrobertgardzinski.memes.orchestration.TagMeme;
import com.jrobertgardzinski.memes.orchestration.TakeMemeDown;
import com.jrobertgardzinski.memes.orchestration.ViewMeme;
import com.jrobertgardzinski.memes.orchestration.WatchErasureBacklog;
import com.jrobertgardzinski.memes.usecase.ContentFlags;
import com.jrobertgardzinski.memes.usecase.DeleteMeme;
import com.jrobertgardzinski.memes.usecase.ImageEncoder;
import com.jrobertgardzinski.memes.usecase.ObjectStore;
import com.jrobertgardzinski.memes.usecase.PurgeUserContent;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.spring.SpringTransactions;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.purge.PurgeRule;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the framework-free scenarios, the bridges that hand them to the runner, and the image
 * optimiser as Spring beans; the repositories are {@code @Component}s discovered by scanning.
 *
 * <p>The runner keeps each scenario's transaction promise on Spring's own transaction manager
 * ({@link SpringTransactions}): the same one the outbox library and the blob stores' after-commit
 * parking listen to, so a scenario's transaction is the one they join.
 */
@Configuration
class MemesConfig {

    @Bean
    ImageLimits imageLimits(@Value("${memes.image.max-dimension:1024}") int maxDimension) {
        return new ImageLimits(maxDimension);
    }

    @Bean
    WebImageOptimizer webImageOptimizer(ImageLimits imageLimits,
                                        @Value("${memes.decode.concurrency:3}") int decodeConcurrency) {
        // the guard is infrastructure (a JVM-wide semaphore sized by an env dial), so it wraps
        // the pure optimizer here — the memes-image module stays free of concurrency policy
        return new ConcurrencyGuardedImageOptimizer(new WebImageOptimizer(imageLimits), imageLimits,
                decodeConcurrency, java.time.Duration.ofSeconds(5));
    }

    @Bean
    UploadAdmission uploadAdmission(
            @Value("${memes.upload.concurrency:8}") int uploadConcurrency) {
        // Sized WITH the container's memory, not guessed: 8 x the 10 MB multipart ceiling is 80 MB
        // of raw uploads at worst, which fits beside the decode budget inside the heap that
        // k8s/base/memes.yaml grants. It used to be Tomcat's default thread count — 200 — which at
        // the same 10 MB is 2000 MB against a ~1075 MiB heap.
        return new UploadAdmission(uploadConcurrency, java.time.Duration.ofSeconds(5));
    }

    @Bean
    ThumbnailSize thumbnailSize(@Value("${memes.image.thumbnail-max-dimension:256}") int maxDimension) {
        return new ThumbnailSize(maxDimension);
    }

    @Bean
    MakeThumbnail makeThumbnail(Transactions transactions, MemeRepository repository, ObjectStore objectStore,
                                WebImageOptimizer optimizer, ThumbnailSize thumbnailSize) {
        return new MakeThumbnail(transactions, repository, objectStore, optimizer, thumbnailSize);
    }

    @Bean
    PublishMeme publishMeme(Transactions transactions, WebImageOptimizer optimizer, MemeRepository repository,
                            MemeContentIndex contentIndex, ObjectStore objectStore) {
        return new PublishMeme(transactions, optimizer, repository, contentIndex, objectStore);
    }

    @Bean
    com.jrobertgardzinski.authors.AuthorDirectory authorDirectory(
            @Value("${security.url}") String securityUrl,
            @Value("${memes.author-names.cache-seconds:60}") long cacheSeconds,
            java.time.Clock clock) {
        org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger("memes.author-names");
        return com.jrobertgardzinski.authors.SecurityAuthorDirectory.overHttp(securityUrl,
                new com.fasterxml.jackson.databind.ObjectMapper(), java.time.Duration.ofSeconds(cacheSeconds), clock,
                failure -> log.warn("author names unavailable, showing content without them: {}", failure.toString()));
    }

    @Bean
    ViewMeme viewMeme(MemeRepository repository, ContentFlags contentFlags) {
        return new ViewMeme(repository, contentFlags);
    }

    @Bean
    ServeMeme serveMeme(Transactions transactions, MemeRepository repository, ObjectStore objectStore,
                        ImageEncoder imageEncoder) {
        return new ServeMeme(transactions, repository, objectStore, imageEncoder);
    }

    @Bean
    RateLimit uploadRate(@Value("${memes.upload.rate-limit-per-minute:12}") int perMinute,
                         java.time.Clock clock) {
        return new RateLimit(perMinute, clock);   // the shared clock bean, same as the hot ranking
    }

    @Bean
    FlagMeme flagMeme(MemeRepository memeRepository, ContentFlags contentFlags) {
        return new FlagMeme(memeRepository, contentFlags);
    }

    /**
     * The teardown itself, plain: it is only ever run inside a scenario's transaction now
     * ({@link TakeMemeDown}), so it needs no transactional decorator of its own.
     */
    @Bean
    DeleteMeme deleteMeme(MemeRepository memeRepository, VoteRepository voteRepository,
                          MemeContentIndex contentIndex, TagRepository tagRepository, MemeEvents memeEvents) {
        return new DeleteMeme(memeRepository, voteRepository, contentIndex, tagRepository, memeEvents);
    }

    @Bean
    TakeMemeDown takeMemeDown(MemeRepository memeRepository, DeleteMeme deleteMeme) {
        return new TakeMemeDown(memeRepository, deleteMeme);
    }

    @Bean
    TagLimits tagLimits(@Value("${memes.tags.max-per-meme:8}") int maxPerMeme) {
        return new TagLimits(maxPerMeme);
    }

    @Bean
    TagMeme tagMeme(MemeRepository repository, TagRepository tagRepository, TagLimits tagLimits) {
        return new TagMeme(repository, tagRepository, tagLimits);
    }

    @Bean
    ShowMemeTags showMemeTags(TagRepository tagRepository) {
        return new ShowMemeTags(tagRepository);
    }

    @Bean
    ShowGallery showGallery(MemeRepository repository, TagRepository tagRepository, ContentFlags contentFlags) {
        return new ShowGallery(repository, tagRepository, contentFlags);
    }

    @Bean
    CastVote castVote(MemeRepository memeRepository, VoteRepository voteRepository) {
        return new CastVote(memeRepository, voteRepository);
    }

    @Bean
    ShowMemeVote showMemeVote(MemeRepository memeRepository, VoteRepository voteRepository) {
        return new ShowMemeVote(memeRepository, voteRepository);
    }

    @Bean
    ShowMemeScores showMemeScores(MemeRepository memeRepository, VoteRepository voteRepository) {
        return new ShowMemeScores(memeRepository, voteRepository);
    }

    @Bean
    ErasureTolerance erasureTolerance(@Value("${memes.erasure.stuck-after-seconds:1800}") long stuckAfterSeconds) {
        return new ErasureTolerance(java.time.Duration.ofSeconds(stuckAfterSeconds));
    }

    @Bean
    WatchErasureBacklog watchErasureBacklog(MemeErasure erasure, ErasureTolerance tolerance,
                                            Observations<Observation> observations, java.time.Clock clock) {
        return new WatchErasureBacklog(erasure, tolerance, observations, clock);
    }

    @Bean
    PurgeRule defaultMemesPurgeRule(@Value("${memes.purge.memes:DELETE}") String rule) {
        return PurgeRule.parse(rule);
    }

    @Bean
    PurgeUserContent purgeUserContent(MemeRepository memeRepository,
                                      MemeErasure erasure,
                                      VoteRepository voteRepository,
                                      MemeContentIndex contentIndex, TagRepository tagRepository,
                                      MemeEvents memeEvents,
                                      PurgePolicyOverride override,
                                      PurgeRule defaultMemesPurgeRule,
                                      org.springframework.transaction.support.TransactionTemplate tx) {
        // transactional decorator — a purge that dies halfway must not strand half the leaver's memes
        return new TransactionalPurgeUserContent(memeRepository, erasure, voteRepository, contentIndex,
                tagRepository, memeEvents, override, defaultMemesPurgeRule, tx);
    }

    /**
     * The saga's reversible step and its inverse. Neither gets a transactional decorator of its own:
     * both are driven exclusively by {@code PurgeCommandsListener}, which already opens ONE
     * transaction per command so the work and the outbox row that reports it commit together —
     * a second template inside it would only nest a participation in the same transaction.
     */
    @Bean
    com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure markUserContentForErasure(
            MemeErasure erasure, java.time.Clock clock) {
        return new com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure(erasure, clock);
    }

    @Bean
    com.jrobertgardzinski.memes.usecase.RestoreUserContent restoreUserContent(
            MemeErasure erasure) {
        return new com.jrobertgardzinski.memes.usecase.RestoreUserContent(erasure);
    }


    @Bean
    RankMemes rankMemes(VoteRepository voteRepository, java.time.Clock clock) {
        return new RankMemes(voteRepository, clock);
    }

    @Bean
    java.time.Clock clock() {
        return java.time.Clock.systemUTC();
    }

    @Bean
    ShowPurgePolicy showPurgePolicy(PurgePolicyOverride override, PurgeRule defaultMemesPurgeRule) {
        return new ShowPurgePolicy(override, defaultMemesPurgeRule);
    }

    @Bean
    SetPurgePolicy setPurgePolicy(PurgePolicyOverride override) {
        return new SetPurgePolicy(override);
    }

    @Bean
    ClearPurgePolicy clearPurgePolicy(PurgePolicyOverride override, PurgeRule defaultMemesPurgeRule) {
        return new ClearPurgePolicy(override, defaultMemesPurgeRule);
    }

    @Bean
    Transactions transactions(org.springframework.transaction.PlatformTransactionManager transactionManager) {
        return new SpringTransactions(transactionManager);
    }

    /**
     * One runner for every scenario of the service. Every run is timed on the metrics endpoint when
     * there is a registry to time it on; without one the runner tells nobody, and runs the same.
     */
    @Bean
    OrchestrationRunner orchestrationRunner(Transactions transactions, ObjectProvider<MeterRegistry> meters) {
        MeterRegistry registry = meters.getIfAvailable();
        return registry == null
                ? new OrchestrationRunner(transactions)
                : new OrchestrationRunner(transactions, new OrchestrationMetrics(registry),
                        com.jrobertgardzinski.orchestration.once.Inbox.NONE);
    }

    @Bean
    GalleryService galleryService(OrchestrationRunner runner, PublishMeme publishMeme, ShowGallery showGallery,
                                  ViewMeme viewMeme, ServeMeme serveMeme, MakeThumbnail makeThumbnail,
                                  FlagMeme flagMeme, TakeMemeDown takeMemeDown) {
        return new GalleryService(runner, publishMeme, showGallery, viewMeme, serveMeme, makeThumbnail,
                flagMeme, takeMemeDown);
    }

    @Bean
    VoteService voteService(OrchestrationRunner runner, CastVote castVote, ShowMemeVote showMemeVote,
                            RankMemes rankMemes, ShowMemeScores showMemeScores) {
        return new VoteService(runner, castVote, showMemeVote, rankMemes, showMemeScores);
    }

    @Bean
    TagService tagService(OrchestrationRunner runner, TagMeme tagMeme, ShowMemeTags showMemeTags) {
        return new TagService(runner, tagMeme, showMemeTags);
    }

    @Bean
    PurgePolicyService purgePolicyService(OrchestrationRunner runner, ShowPurgePolicy showPurgePolicy,
                                          SetPurgePolicy setPurgePolicy, ClearPurgePolicy clearPurgePolicy) {
        return new PurgePolicyService(runner, showPurgePolicy, setPurgePolicy, clearPurgePolicy);
    }

    @Bean
    ErasureBacklogService erasureBacklogService(OrchestrationRunner runner, WatchErasureBacklog watchErasureBacklog) {
        return new ErasureBacklogService(runner, watchErasureBacklog);
    }
}

