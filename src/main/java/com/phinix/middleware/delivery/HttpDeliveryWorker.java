package com.phinix.middleware.delivery;

import com.phinix.middleware.config.MiddlewareProperties;
import com.phinix.middleware.audit.MessageAuditLogger;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.results.ResultMessage;
import com.phinix.middleware.results.RelationalResultReader;
import com.phinix.middleware.results.ResultFinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.util.UUID;
import java.util.Map;

@Component
public class HttpDeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(HttpDeliveryWorker.class);
    private final QueueStore store;
    private final MiddlewareProperties properties;
    private final JsonMapper json;
    private final HttpClient client;
    private final MessageAuditLogger audit;
    private final RelationalResultReader relational;
    public HttpDeliveryWorker(QueueStore store, MiddlewareProperties properties, JsonMapper json,
                              MessageAuditLogger audit, RelationalResultReader relational) {
        this.store = store; this.properties = properties; this.json = json; this.audit = audit;
        this.relational = relational;
        client = HttpClient.newBuilder().connectTimeout(properties.delivery().connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }
    @Scheduled(fixedDelayString = "${middleware.delivery.poll-millis:500}")
    public void poll() {
        if (blank(properties.delivery().resultsUrl()) && blank(properties.delivery().queriesUrl())) return;
        try { store.claim(Channel.HTTP).ifPresent(this::deliver); }
        catch (RuntimeException failure) { log.error("HTTP queue worker failed ({})", failure.getClass().getSimpleName()); }
    }
    private void deliver(Job job) {
        String payload = null;
        try {
            Inbox incoming = store.inbox(UUID.fromString(job.messageId()));
            String kind = incoming.kind();
            if ("QUERY".equals(kind) && blank(properties.delivery().queriesUrl())) {
                store.handledLocally(job);
                return;
            }
            // Also protects preliminary messages parsed before this delivery rule was installed.
            ResultMessage mapped = relational.read(incoming);
            if (ResultFinality.hasResults(mapped) && !ResultFinality.allResultsFinal(mapped)) {
                store.withholdPreliminary(job);
                return;
            }
            payload = store.httpPayload(job.id()).orElseGet(() -> {
                return json.writeValueAsString(new ResultEnvelope(1, incoming.id(), incoming.instrumentId(), kind,
                        incoming.receivedAt(), properties.sourceZone().getId(), mapped, incoming.rawAstm()));
            });
            // Keep the exact outgoing body even if the process stops during the network call.
            store.prepareHttpPayload(job, payload);
            String url = "QUERY".equals(kind) ? properties.delivery().queriesUrl() : properties.delivery().resultsUrl();
            if (blank(url)) { store.fail(job, false, "No HTTP destination configured for this message kind", payload); return; }
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(properties.delivery().requestTimeout())
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .header("Idempotency-Key", incoming.id().toString())
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            if (!blank(properties.delivery().bearerToken()))
                request.header("Authorization", "Bearer " + properties.delivery().bearerToken());
            var outgoing = request.build();
            audit.job(Stage.HTTP_SEND_ATTEMPT, job, Map.of("method", "POST", "destination", MessageAuditLogger.destination(url),
                    "contentType", "application/json", "idempotencyKey", incoming.id(), "httpBody", payload));
            int status = client.send(outgoing, HttpResponse.BodyHandlers.discarding()).statusCode();
            audit.job(Stage.HTTP_RESPONSE, job, Map.of("httpStatus", status));
            if (status >= 200 && status < 300) store.succeed(job, payload);
            else store.fail(job, !(status == 408 || status == 429 || status >= 500), "Downstream HTTP status " + status, payload);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            audit.job(Stage.HTTP_SEND_FAILED, job, Map.of("error", "HTTP delivery interrupted; prior receipt may be uncertain"));
            store.fail(job, false, "HTTP delivery interrupted; prior receipt may be uncertain", payload);
        } catch (IOException network) {
            audit.job(Stage.HTTP_SEND_FAILED, job, Map.of("error", "HTTP connection/timeout failure", "exceptionType", network.getClass().getSimpleName()));
            store.fail(job, false, "HTTP connection/timeout failure; retry uses the same eventId", payload);
        } catch (IllegalArgumentException | IllegalStateException configuration) {
            audit.job(Stage.HTTP_SEND_FAILED, job, Map.of("error", "HTTP payload configuration or relational data error"));
            store.fail(job, true, "HTTP payload configuration or relational data error", payload);
        }
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
