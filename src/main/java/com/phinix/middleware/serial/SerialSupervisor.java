package com.phinix.middleware.serial;

import com.phinix.middleware.astm.AstmSession;
import com.phinix.middleware.audit.MessageAuditLogger;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.config.MiddlewareProperties;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class SerialSupervisor {
    private static final Logger log = LoggerFactory.getLogger(SerialSupervisor.class);
    private final MiddlewareProperties properties;
    private final SerialConnectionFactory factory;
    private final QueueStore store;
    private final MessageAuditLogger audit;
    private volatile boolean running;
    private volatile SerialConnection connection;
    private volatile String connectionState = "DISABLED", protocolState = "IDLE", lastError = "";
    private volatile Instant connectedAt;
    private volatile Instant lastReceivedAt, lastSentAt;
    private final AtomicLong receivedBytes = new AtomicLong(), sentBytes = new AtomicLong();
    private Thread thread;

    public SerialSupervisor(MiddlewareProperties properties, SerialConnectionFactory factory, QueueStore store, MessageAuditLogger audit) {
        this.properties = properties; this.factory = factory; this.store = store; this.audit = audit;
    }
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!properties.serial().enabled()) return;
        running = true;
        thread = Thread.ofPlatform().name("epicenter-serial").daemon(true).start(this::run);
    }
    private void run() {
        long delay = properties.serial().reconnectInitial().toMillis();
        while (running) {
            AstmSession session = null;
            AtomicReference<Job> current = new AtomicReference<>();
            try {
                connectionState = "CONNECTING";
                connection = factory.open();
                connectionState = "CONNECTED"; connectedAt = Instant.now(); lastError = "";
                log.info("EpiCenter serial connection opened");
                session = new AstmSession(properties.astm(), store, bytes -> {
                    connection.write(bytes);
                    sentBytes.addAndGet(bytes.length);
                    lastSentAt = Instant.now();
                }, new AstmSession.Completion() {
                    @Override public void acknowledged(AstmSession.Outbound outgoing) {
                        Job claim = owned(outgoing);
                        store.succeed(claim, null);
                        current.set(null);
                    }
                    @Override public void failed(AstmSession.Outbound outgoing, String reason) {
                        Job claim = owned(outgoing);
                        store.fail(claim, false, reason, null);
                        current.set(null);
                    }
                    private Job owned(AstmSession.Outbound outgoing) {
                        Job claim = current.get();
                        if (claim == null || !claim.claimToken().toString().equals(outgoing.token()))
                            throw new IllegalStateException("Serial queue ownership changed");
                        return claim;
                    }
                });
                while (running && connection.isOpen()) {
                    int value = connection.read(Duration.ofMillis(100));
                    long now = monotonicMillis();
                    if (value >= 0) {
                        receivedBytes.incrementAndGet(); lastReceivedAt = Instant.now();
                        session.accept(value, now);
                    }
                    session.tick(now);
                    protocolState = session.state().name();
                    if (session.canOffer(now)) {
                        Job claim = store.claim(Channel.SERIAL).orElse(null);
                        if (claim != null) {
                            current.set(claim);
                            try {
                                String raw = store.order(claim.messageId()).rawAstm();
                                audit.job(Stage.ASTM_SEND_ATTEMPT, claim, Map.of("rawAstm", raw, "port", properties.serial().port()));
                                session.offer(new AstmSession.Outbound(claim.claimToken().toString(), raw), now);
                            }
                            catch (IllegalArgumentException badMessage) { store.fail(claim, true, "Outbound ASTM encoding failed", null); current.set(null); }
                        }
                    }
                    // Reset reconnect backoff only after a healthy connection has run for a while.
                    if (connectedAt.plusSeconds(10).isBefore(Instant.now())) delay = properties.serial().reconnectInitial().toMillis();
                }
                if (running) throw new IOException("Serial connection closed");
            } catch (Exception failure) {
                lastError = failure instanceof IOException ? failure.getMessage() : "Serial worker/storage failure";
                if (running) log.warn("Serial connection unavailable; queued orders will be retried ({})", failure.getClass().getSimpleName());
            } finally {
                if (connection != null) connection.close();
                connection = null;
                if (session != null) {
                    try { session.disconnected("Serial connection interrupted; remote receipt may be uncertain"); }
                    catch (RuntimeException storageFailure) { log.error("Could not record interrupted serial delivery; startup recovery will retry it"); }
                }
                // A claimed order can exist before offer() starts; recover that ownership too.
                Job unfinished = current.get();
                if (unfinished != null) {
                    try {
                        store.fail(unfinished, false, "Serial worker interrupted", null);
                    } catch (RuntimeException failure) { log.error("Could not release serial queue ownership"); }
                }
                connectionState = running ? "RECONNECTING" : "STOPPED";
                protocolState = "IDLE";
            }
            if (running) {
                try { Thread.sleep(delay); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
                delay = Math.min(properties.serial().reconnectMax().toMillis(), Math.max(1, delay * 2));
            }
        }
    }
    public Map<String, Object> status() {
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("enabled", properties.serial().enabled());
        state.put("port", java.util.Objects.toString(properties.serial().port(), ""));
        state.put("connection", connectionState);
        state.put("protocol", protocolState);
        state.put("lastError", lastError);
        state.put("settings", properties.serial().baudRate() + " / " + properties.serial().dataBits() + " / " + properties.serial().parity() + " / " + properties.serial().stopBits());
        state.put("receivedBytes", receivedBytes.get());
        state.put("sentBytes", sentBytes.get());
        state.put("lastReceivedAt", lastReceivedAt);
        state.put("lastSentAt", lastSentAt);
        return state;
    }
    public java.util.List<SerialConnectionFactory.PortInfo> ports() { return factory.ports(); }
    @PreDestroy public void stop() {
        running = false;
        SerialConnection active = connection;
        if (active != null) active.close();
        if (thread != null) {
            thread.interrupt();
            try { thread.join(5000); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }
    private static long monotonicMillis() { return System.nanoTime() / 1_000_000; }
}
