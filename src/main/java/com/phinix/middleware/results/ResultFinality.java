package com.phinix.middleware.results;

/** An ASTM transmission can finish while its clinical results remain preliminary. */
public final class ResultFinality {
    private ResultFinality() {}

    public static boolean hasResults(ResultMessage message) {
        return message.patients().stream().flatMap(patient -> patient.orders().stream())
                .anyMatch(order -> !order.results().isEmpty());
    }

    public static boolean allResultsFinal(ResultMessage message) {
        return hasResults(message) && message.patients().stream()
                .flatMap(patient -> patient.orders().stream())
                .flatMap(order -> order.results().stream())
                .allMatch(result -> "F".equals(result.preliminaryFinal()));
    }
}
