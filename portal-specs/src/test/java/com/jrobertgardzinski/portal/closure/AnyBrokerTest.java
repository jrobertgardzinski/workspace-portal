package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.portal.closure.AnyBroker.Message;
import com.jrobertgardzinski.portal.closure.AnyBroker.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the broker promises holds in every run, and the trouble it may make happens in some. */
class AnyBrokerTest {

    private static final int SEEDS = 300;

    record Sent(String key, int n) {
    }

    private static final List<Sent> SENT = List.of(
            new Sent("anna", 1), new Sent("bob", 1), new Sent("anna", 2),
            new Sent("bob", 2), new Sent("anna", 3), new Sent("bob", 3));

    @Test
    @DisplayName("in order per key: nothing is lost, keys keep their order, and some runs bring duplicates")
    void per_key() {
        boolean someRunDuplicates = false;
        boolean someRunMixesTheKeys = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            AnyBroker<Sent> broker = run(Order.PER_KEY, seed);
            List<Sent> first = firstArrivals(broker);

            assertEquals(new HashSet<>(SENT), new HashSet<>(first));
            assertTrue(inOrderWithinEachKey(first), "seed " + seed);
            someRunDuplicates |= broker.delivered().size() > SENT.size();
            someRunMixesTheKeys |= !first.equals(SENT);
        }
        assertTrue(someRunDuplicates);
        assertTrue(someRunMixesTheKeys);
    }

    @Test
    @DisplayName("in no order: some run brings a key's later message before its earlier one")
    void no_order() {
        assertTrue(LongStream.range(0, SEEDS)
                .anyMatch(seed -> !inOrderWithinEachKey(firstArrivals(run(Order.NONE, seed)))));
    }

    @Test
    @DisplayName("the same seed, the same run")
    void a_seed_repeats_its_run() {
        assertEquals(run(Order.NONE, 42).delivered(), run(Order.NONE, 42).delivered());
    }

    @Test
    @DisplayName("a consumer that throws gets the message again, before the later ones of its key")
    void a_failing_consumer() {
        AnyBroker<Sent> broker = new AnyBroker<>(Order.PER_KEY, Sent::key);
        int[] failuresLeft = {2};
        Set<Sent> handled = new LinkedHashSet<>();
        broker.subscribe(Sent.class, message -> {
            if (message.payload().n() == 1 && failuresLeft[0]-- > 0) {
                throw new IllegalStateException("the database blinked");
            }
            handled.add(message.payload());
        });
        broker.enqueue(new Sent("anna", 1));
        broker.enqueue(new Sent("anna", 2));

        broker.deliverAll(7);

        assertEquals(List.of(new Sent("anna", 1), new Sent("anna", 2)), List.copyOf(handled));
    }

    @Test
    @DisplayName("a message its consumer always fails on goes to the dead letters")
    void a_poison_message() {
        AnyBroker<Sent> broker = new AnyBroker<>(Order.PER_KEY, Sent::key);
        broker.subscribe(Sent.class, message -> {
            throw new IllegalStateException("never");
        });
        broker.enqueue(new Sent("anna", 1));

        broker.deliverAll(7);

        assertEquals(List.of(new Sent("anna", 1)), broker.deadLetters().stream().map(Message::payload).toList());
        assertEquals(List.of(), broker.delivered());
    }

    private static AnyBroker<Sent> run(Order order, long seed) {
        AnyBroker<Sent> broker = new AnyBroker<>(order, Sent::key);
        SENT.forEach(broker::enqueue);
        broker.deliverAll(seed);
        return broker;
    }

    /** Each message's first arrival, in the order they arrived. */
    private static List<Sent> firstArrivals(AnyBroker<Sent> broker) {
        return broker.delivered().stream().map(Message::payload).distinct().toList();
    }

    private static boolean inOrderWithinEachKey(List<Sent> arrivals) {
        Map<String, Integer> last = new HashMap<>();
        for (Sent sent : arrivals) {
            if (last.getOrDefault(sent.key(), 0) > sent.n()) {
                return false;
            }
            last.put(sent.key(), sent.n());
        }
        return true;
    }
}
