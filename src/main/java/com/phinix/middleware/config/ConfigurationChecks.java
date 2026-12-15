package com.phinix.middleware.config;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.time.Duration;
import java.util.List;

@Component
public class ConfigurationChecks {
    private final MiddlewareProperties p;
    public ConfigurationChecks(MiddlewareProperties p) { this.p = p; }
    @PostConstruct void validate() {
        for (Duration duration : List.of(p.serial().reconnectInitial(), p.serial().reconnectMax(), p.astm().ackTimeout(),
                p.astm().receiveTimeout(), p.astm().busyBackoff(), p.astm().contentionBackoff(),
                p.delivery().connectTimeout(), p.delivery().requestTimeout(), p.queue().retryInitial(), p.queue().retryMax(), p.queue().lease()))
            if (duration.isZero() || duration.isNegative()) throw new IllegalArgumentException("All timeouts and backoffs must be positive");
        if (p.queue().lease().compareTo(p.delivery().requestTimeout().plusSeconds(5)) <= 0)
            throw new IllegalArgumentException("Queue lease must exceed HTTP request timeout by more than 5 seconds");
        if (p.serial().enabled() && (p.serial().port() == null || p.serial().port().isBlank()))
            throw new IllegalArgumentException("SERIAL_PORT must be set when SERIAL_ENABLED=true");
        if (!List.of("NONE", "ODD", "EVEN").contains(p.serial().parity())) throw new IllegalArgumentException("Unsupported serial parity");
        if (!List.of("NONE", "RTS_CTS").contains(p.serial().flowControl())) throw new IllegalArgumentException("Unsupported serial flow control");
        for (String target : List.of(p.delivery().resultsUrl(), p.delivery().queriesUrl())) {
            if (target == null || target.isBlank()) continue;
            URI uri = URI.create(target);
            if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) || uri.getHost() == null || uri.getUserInfo() != null)
                throw new IllegalArgumentException("Delivery URLs must be HTTP(S) without embedded credentials");
        }
    }
}
