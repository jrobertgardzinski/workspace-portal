package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One way of grouping the portal's parts into services: the parts of one service share a database,
 * and every service has its own.
 *
 * <p>While a transaction is open in one database, a write or a read-write transaction in another is
 * refused with {@link DistributedTransaction}: no rollback would take back both. So one transaction
 * over several parts passes only where they are one service, and a saga passes everywhere.
 */
final class Arrangement {

    /** Work that one transaction would have to take back in two databases. */
    static final class DistributedTransaction extends IllegalStateException {

        DistributedTransaction(String message) {
            super(message);
        }
    }

    private final String name;
    private final Map<String, String> serviceOf;
    private final Map<String, FakeTransactions> databases = new LinkedHashMap<>();

    private Arrangement(List<List<String>> services) {
        this.name = services.stream().map(parts -> "{" + String.join(", ", parts) + "}").collect(Collectors.joining(" "));
        this.serviceOf = new LinkedHashMap<>();
        services.forEach(parts -> parts.forEach(part -> serviceOf.put(part, String.join("+", parts))));
        serviceOf.values().forEach(service ->
                databases.computeIfAbsent(service, s -> new FakeTransactions(() -> refuseWhileAnotherIsOpen(s))));
    }

    /** Every way these parts can be grouped, each once: from the monolith to one service each. */
    static Stream<Arrangement> everyOf(String... parts) {
        return groupings(List.of(parts)).stream().map(Arrangement::new);
    }

    /** The set partitions of {@code parts}: the first part joins each group of a grouping of the rest, or stands alone. */
    private static List<List<List<String>>> groupings(List<String> parts) {
        if (parts.isEmpty()) {
            return List.of(List.of());
        }
        String first = parts.getFirst();
        List<List<List<String>>> all = new ArrayList<>();
        for (List<List<String>> rest : groupings(parts.subList(1, parts.size()))) {
            List<List<String>> alone = new ArrayList<>();
            alone.add(List.of(first));
            alone.addAll(rest);
            all.add(alone);
            for (int i = 0; i < rest.size(); i++) {
                List<List<String>> joined = new ArrayList<>(rest);
                List<String> group = new ArrayList<>();
                group.add(first);
                group.addAll(rest.get(i));
                joined.set(i, List.copyOf(group));
                all.add(joined);
            }
        }
        return all;
    }

    /** The database this part keeps its rows in. */
    FakeTransactions database(String part) {
        return databases.get(serviceOf.get(part));
    }

    /** What runs this part's scenarios, in the part's own database. */
    OrchestrationRunner runner(String part) {
        return new OrchestrationRunner(database(part));
    }

    private void refuseWhileAnotherIsOpen(String service) {
        databases.forEach((other, database) -> {
            if (!other.equals(service) && database.isOpen()) {
                throw new DistributedTransaction("a write to " + service + " while a transaction is open in " + other
                        + ": in " + name + " these are two databases, and no transaction takes back both");
            }
        });
    }

    @Override
    public String toString() {
        return name;
    }
}
