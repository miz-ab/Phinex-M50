package com.phinix.middleware.results;

import com.phinix.middleware.audit.MessageAuditEvent;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.queue.QueueModels.ProcessedMessage;
import com.phinix.middleware.queue.QueueStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/** Local processing continues even when no CMS URL exists or the CMS is offline. */
@Component
public class ResultProcessingWorker {
    private static final Logger log = LoggerFactory.getLogger(ResultProcessingWorker.class);
    private final QueueStore store;
    private final EpicenterMessageParser parser;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public ResultProcessingWorker(QueueStore store, EpicenterMessageParser parser, JsonMapper json, ApplicationEventPublisher events) {
        this.store = store; this.parser = parser; this.json = json; this.events = events;
    }

    @Scheduled(fixedDelayString = "${middleware.processing.poll-millis:250}")
    public void poll() {
        try { processOne(); }
        catch (RuntimeException failure) { log.error("Local ASTM processing failed; raw message retained for retry ({})", failure.getClass().getSimpleName()); }
    }

    public boolean processOne() {
        return store.processNextInbox(incoming -> {
            ResultMessage parsed;
            try { parsed = parser.parse(incoming.rawAstm()); }
            catch (IllegalArgumentException invalid) {
                String error = "ASTM logical parsing failed; inspect retained raw message and field mappings";
                events.publishEvent(new MessageAuditEvent(Stage.JSON_TRANSFORM_FAILED, incoming.id().toString(), Map.of("error", error)));
                return new ProcessedMessage(incoming.kind(), null, error);
            }
            boolean hasResults = parsed.patients().stream().flatMap(p -> p.orders().stream()).anyMatch(o -> !o.results().isEmpty());
            String kind = parsed.queries().isEmpty() ? (hasResults ? "RESULT" : "CONTROL") : (hasResults ? "MIXED" : "QUERY");
            String persisted = json.writeValueAsString(parsed);
            events.publishEvent(new MessageAuditEvent(Stage.JSON_TRANSFORMED, incoming.id().toString(), Map.of("kind", kind, "transformed", parsed)));
            return new ProcessedMessage(kind, persisted, null);
        });
    }
}
