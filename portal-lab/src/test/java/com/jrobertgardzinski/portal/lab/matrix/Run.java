package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.memes.orchestration.TakeMemeDown;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.RefusingAccounts;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

/**
 * One closure, from the seeded world to a broker with nothing left to deliver, and what the laws
 * said about it.
 *
 * <p>P1 and P3 are read after the scenario, after every delivery and at the end; P2 at the end of a
 * run in which something went wrong and the account is still there. A consumer that threw, or a
 * message the broker gave up on, breaks the laws of the run — except a consumer refused by the
 * architecture, which makes the run a refusal, and the refusing account, which is the fault the run
 * injected. A run that proves nothing — the closure never started, or never came to a decision —
 * is not a verdict but a fault of the lab, and throws.
 *
 * <p>In every run but {@link Fault#NONE} the clocks run: {@value #TICKS} ticks of 30 s, drawn by
 * the broker among the other messages, each running identity's give-up job and the design's own
 * sweeper (stage 5). When the broker runs dry the clocks go on, a tick at a time, until every timer
 * has had its say: past minute 13 and {@value #QUIET_TICKS} ticks in a row with nothing but ticks
 * delivered and nothing changed. A run is read where nothing more would happen, not where the
 * ticks ran out — a consumer that lagged ten minutes must not leave a case the sweeper would
 * still have given up on.
 */
public final class Run {

    static final int TICKS = 30;
    /** Longer than a sweeper's round: a case is overdue strictly after 120 s. */
    static final int QUIET_TICKS = 6;
    /** After identity gives the account back (12 min, strictly after). */
    static final Instant SETTLED = World.START.plus(Duration.ofMinutes(13));
    /** A design that never goes quiet within the hour is a fault of the lab, not a verdict. */
    static final int MOST_TICKS_AFTER = 120;
    /**
     * When the unsent commands leave: after offboarding would have given up on a case it opened at
     * once (four rounds of 120 s, the first two ticks late: 10 min), before identity gives the
     * account back (12 min, strictly after: 12.5).
     */
    static final Instant LATE = World.START.plus(Duration.ofMinutes(11));

    /** What goes wrong in the run. */
    public enum Fault {
        NONE("konto odchodzi"),
        ACCOUNT_REFUSES("konto odmawia"),
        A_PART_IS_SILENT("collections milczy do końca przebiegu, a alice zdejmuje ukryty mem"),
        MARK_UNSENT("relay outboxu offboardingu nie działa do 11. minuty"),
        CLOCKS_RACE("tożsamość poddaje się po 6 min, collections nie działa do 7.");

        private final String words;

        Fault(String words) {
            this.words = words;
        }

        boolean clocksRun() {
            return this != NONE;
        }

        private void prepare(World world) {
            switch (this) {
                case NONE -> { }
                case ACCOUNT_REFUSES -> world.identity().accounts().refuseDeletion();
                case A_PART_IS_SILENT -> world.wire().downUntil(Parts.COLLECTIONS, Instant.MAX);
                case MARK_UNSENT -> world.wire().unrelayedUntil(post -> Wire.CONTENT_COMMANDS.equals(post.topic())
                        || Wire.OFFBOARDING_EVENTS.equals(post.topic()), LATE);
                case CLOCKS_RACE -> {
                    world.identity().givesUpAfter(Duration.ofMinutes(6));
                    world.wire().downUntil(Parts.COLLECTIONS, World.START.plus(Duration.ofMinutes(7)));
                }
            }
        }

        @Override
        public String toString() {
            return words;
        }
    }

    /** A law broken in this run, and how. */
    public record Broken(Law law, String sentence) {
    }

    /**
     * @param refusedByArchitecture the design opened a transaction across two databases, and the architecture
     *                        refused it: the design cannot be deployed in this arrangement
     * @param broken          the laws this run broke, each once, in the order they broke
     * @param checked         the laws this run was read for: P2 only when the account stayed
     * @param observed        the snapshots the laws were read on, seeded first
     * @param topics          the topics something was posted on, for the cost of the design
     * @param aliceWasTold    what alice heard when she took down a meme the closure had hidden, or
     *                        null when she did not get to
     */
    public record Outcome(boolean refusedByArchitecture, List<Broken> broken, Set<Law> checked, List<Snapshot> observed,
                          List<String> topics, String aliceWasTold) {
    }

    private Run() {
    }

    public static Outcome of(Architecture architecture, World.Contract contract, Fault fault, long seed,
                             Function<World, ContentPurge> design) {
        World world = new World(architecture, contract).seeded();
        Snapshot seeded = world.snapshot();
        List<Snapshot> observed = new ArrayList<>(List.of(seeded));
        Map<Law, Broken> broken = new EnumMap<>(Law.class);
        Set<Law> checked = EnumSet.of(Law.P1, Law.P3);
        fault.prepare(world);

        Optional<StartAccountDeletion.Result> answered = Optional.empty();
        boolean refusedByArchitecture = false;
        boolean diedOnTheAccount = false;
        String[] aliceWasTold = {null};
        world.wire().afterEachDelivery(() -> {
            Snapshot now = observe(world, seeded, observed, broken, Law.P1, Law.P3);
            if (fault == Fault.A_PART_IS_SILENT && aliceWasTold[0] == null && now.memesHidden() > 0) {
                // the closure has her memes out of sight, and she takes the first one down herself
                aliceWasTold[0] = world.architecture().runner(Parts.MEMES).run(world.memes().takeMemeDown(),
                        new TakeMemeDown.Input(World.firstMemeOfAlice(), world.alice(), false)).toString();
                observe(world, seeded, observed, broken, Law.P1, Law.P3);
            }
        });
        try {
            answered = Optional.of(world.aliceClosesHerAccount(design));
        } catch (Architecture.DistributedTransaction refused) {
            refusedByArchitecture = true;
        } catch (RefusingAccounts.AccountDeletionRefused refused) {
            diedOnTheAccount = true;
        }
        observe(world, seeded, observed, broken, Law.P1, Law.P3);

        Random adversary = new Random(seed);
        if (fault.clocksRun()) {
            world.wire().tick(TICKS);
        }
        world.wire().broker().deliverAll(adversary);
        if (fault.clocksRun()) {
            untilQuiet(world, adversary);
        }

        Snapshot last = observe(world, seeded, observed, broken, Law.P1, Law.P3);
        if (fault != Fault.NONE && last.accountExists()) {
            checked.add(Law.P2);
            observe(world, seeded, observed, broken, Law.P2);
        }
        List<String> faults = new ArrayList<>();
        for (Wire.Failure failure : world.wire().failures()) {
            if (failure.refusedByArchitecture()) {
                refusedByArchitecture = true;
            } else if (!(failure.cause() instanceof RefusingAccounts.AccountDeletionRefused)) {
                // a refusing account is the fault this run injected; anything else is the design's
                faults.add(failure.toString());
            }
        }
        // a message the refusing account sent to the dead letters is the fault this run injected
        // too; one that died of anything else is the design's
        long dead = world.wire().broker().deadLetters().stream()
                .filter(letter -> !diedOfTheRefusal(world.wire().failures(), letter.id()))
                .count();
        if (dead > 0) {
            faults.add("martwych wiadomości " + dead);
        }
        if (!faults.isEmpty()) {
            String sentence = String.join("; ", faults);
            for (Law law : checked) {
                if (law != Law.P3) {
                    broken.putIfAbsent(law, new Broken(law, sentence));
                }
            }
        }

        boolean started = refusedByArchitecture || diedOnTheAccount
                || answered.filter(StartAccountDeletion.Result.OwnAccountClosing.class::isInstance).isPresent();
        // reached: the account was seen gone once, or refused once, or — with the clocks running —
        // the deletion was settled one way or the other; whatever came after
        boolean seenGone = observed.stream().anyMatch(snapshot -> !snapshot.accountExists());
        boolean reached = refusedByArchitecture || switch (fault) {
            case NONE -> seenGone;
            case ACCOUNT_REFUSES -> world.identity().accounts().refusals() > 0 || settled(world);
            default -> seenGone || settled(world);
        };
        if (!started || !reached) {
            throw new AssertionError("an empty run proves nothing: " + fault + ", answered " + answered
                    + ", account there " + last.accountExists()
                    + ", refusals " + world.identity().accounts().refusals());
        }
        List<String> topics = world.wire().posted().stream().map(Wire.Post::topic).distinct().sorted().toList();
        return new Outcome(refusedByArchitecture, List.copyOf(broken.values()), Set.copyOf(checked), List.copyOf(observed),
                topics, aliceWasTold[0]);
    }

    private static void untilQuiet(World world, Random adversary) {
        int quiet = 0;
        for (int tick = 0; tick < MOST_TICKS_AFTER; tick++) {
            if (quiet >= QUIET_TICKS && !world.clock().instant().isBefore(SETTLED)) {
                return;
            }
            int delivered = world.wire().broker().delivered().size();
            Snapshot was = world.snapshot();
            world.wire().tick(1);
            world.wire().broker().deliverAll(adversary);
            // a tick the broker delivered twice is still only time passing
            List<Wire.Copy> since = world.wire().broker().delivered()
                    .subList(delivered, world.wire().broker().delivered().size()).stream()
                    .map(message -> message.payload()).toList();
            boolean nothing = since.stream().allMatch(copy -> World.TIME.equals(copy.group()))
                    && world.snapshot().equals(was);
            quiet = nothing ? quiet + 1 : 0;
        }
        throw new AssertionError("the clocks never went quiet: " + world.clock().instant());
    }

    /** Identity's deletion was begun and is no longer running: completed, or given up. */
    private static boolean settled(World world) {
        String alice = World.ALICE.value();
        return !world.identity().deletions().isRunning(alice)
                && (world.identity().deletions().lastSagaWasCompensated(alice)
                || world.identity().accounts().findBy(World.ALICE).isEmpty());
    }

    private static boolean diedOfTheRefusal(List<Wire.Failure> failures, String messageId) {
        List<Wire.Failure> its = failures.stream().filter(failure -> failure.messageId().equals(messageId)).toList();
        return !its.isEmpty() && its.stream().allMatch(failure -> failure.cause() instanceof RefusingAccounts.AccountDeletionRefused);
    }

    private static Snapshot observe(World world, Snapshot seeded, List<Snapshot> observed,
                                    Map<Law, Broken> broken, Law... laws) {
        Snapshot now = world.snapshot();
        List<Snapshot> before = List.copyOf(observed);
        if (!now.equals(observed.getLast())) {
            observed.add(now);
        }
        for (Law law : laws) {
            law.brokenBy(seeded, before, now)
                    .ifPresent(sentence -> broken.putIfAbsent(law, new Broken(law, sentence)));
        }
        return now;
    }
}
