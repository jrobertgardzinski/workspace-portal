package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Estate;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.portal.lab.world.RefusingAccounts;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.orchestration.account.StartAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * One closure, from the seeded world to a broker with nothing left to deliver, and what the laws
 * said about it.
 *
 * <p>P1 is read after the scenario, after every delivery and at the end; P2 at the end of a run in
 * which the account refused. A consumer that threw, or a message the broker gave up on, breaks the
 * laws of the run — except a consumer refused by the estate, which makes the run a refusal, and the
 * refusing account, which is the fault the run injected. A run that proves nothing — the closure
 * never started, or never reached the account — is not a verdict but a fault of the lab, and
 * throws.
 */
public final class Run {

    /** What happens to the account when something asks it to go. */
    public enum Fault {
        NONE("konto odchodzi"),
        ACCOUNT_REFUSES("konto odmawia");

        private final String words;

        Fault(String words) {
            this.words = words;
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
     * @param refusedByEstate the design opened a transaction across two databases, and the estate
     *                        refused it: the design cannot be deployed in this arrangement
     * @param broken          the laws this run broke, each once, in the order they broke
     * @param observed        the snapshots the laws were read on, seeded first
     * @param topics          the topics something was posted on, for the cost of the design
     */
    public record Outcome(boolean refusedByEstate, List<Broken> broken, List<Snapshot> observed, List<String> topics) {
    }

    private Run() {
    }

    public static Outcome of(Estate estate, World.Contract contract, Fault fault, long seed,
                             Function<World, ContentPurge> design) {
        World world = new World(estate, contract).seeded();
        Snapshot seeded = world.snapshot();
        List<Snapshot> observed = new ArrayList<>(List.of(seeded));
        Map<Law, Broken> broken = new EnumMap<>(Law.class);
        if (fault == Fault.ACCOUNT_REFUSES) {
            world.identity().accounts().refuseDeletion();
        }

        Optional<StartAccountDeletion.Result> answered = Optional.empty();
        boolean refusedByEstate = false;
        boolean diedOnTheAccount = false;
        world.wire().afterEachDelivery(() -> observe(world, seeded, observed, broken, Law.P1, Law.P3));
        try {
            answered = Optional.of(world.aliceClosesHerAccount(design));
        } catch (Estate.DistributedTransaction refused) {
            refusedByEstate = true;
        } catch (RefusingAccounts.AccountRefused refused) {
            diedOnTheAccount = true;
        }
        observe(world, seeded, observed, broken, Law.P1, Law.P3);

        world.wire().broker().deliverAll(seed);

        Snapshot last = observe(world, seeded, observed, broken, Law.P1, Law.P3);
        if (fault == Fault.ACCOUNT_REFUSES) {
            observe(world, seeded, observed, broken, Law.P2);
        }
        List<String> faults = new ArrayList<>();
        for (Wire.Failure failure : world.wire().failures()) {
            if (failure.refusedByEstate()) {
                refusedByEstate = true;
            } else if (!(failure.cause() instanceof RefusingAccounts.AccountRefused)) {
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
            broken.putIfAbsent(Law.P1, new Broken(Law.P1, sentence));
            if (fault == Fault.ACCOUNT_REFUSES) {
                broken.putIfAbsent(Law.P2, new Broken(Law.P2, sentence));
            }
        }

        boolean started = refusedByEstate || diedOnTheAccount
                || answered.filter(StartAccountDeletion.Result.OwnAccountClosing.class::isInstance).isPresent();
        // reached: the account was seen gone once, or refused once — whatever came after
        boolean reached = refusedByEstate || (fault == Fault.NONE
                ? observed.stream().anyMatch(snapshot -> !snapshot.accountExists())
                : world.identity().accounts().refusals() > 0);
        if (!started || !reached) {
            throw new AssertionError("an empty run proves nothing: " + fault + ", answered " + answered
                    + ", account there " + last.accountExists()
                    + ", refusals " + world.identity().accounts().refusals());
        }
        List<String> topics = world.wire().posted().stream().map(Wire.Post::topic).distinct().sorted().toList();
        return new Outcome(refusedByEstate, List.copyOf(broken.values()), List.copyOf(observed), topics);
    }

    private static boolean diedOfTheRefusal(List<Wire.Failure> failures, String messageId) {
        List<Wire.Failure> its = failures.stream().filter(failure -> failure.messageId().equals(messageId)).toList();
        return !its.isEmpty() && its.stream().allMatch(failure -> failure.cause() instanceof RefusingAccounts.AccountRefused);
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
