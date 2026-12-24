package com.phinix.middleware.results;

import com.phinix.middleware.audit.MessageAuditEvent;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.queue.QueueModels.ProcessedMessage;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.portal.PortalOrderService;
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
    private final AstmRelationalStore relational;
    private final PortalOrderService portal;

    public ResultProcessingWorker(QueueStore store, EpicenterMessageParser parser, JsonMapper json,
                                  ApplicationEventPublisher events, AstmRelationalStore relational,
                                  PortalOrderService portal) {
        this.store = store; this.parser = parser; this.json = json; this.events = events;
        this.relational = relational; this.portal = portal;
    }

    @Scheduled(fixedDelayString = "${middleware.processing.poll-millis:250}")
    public void poll() {
        try { if (!processOne()) projectOne(); }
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
            boolean hasResults = ResultFinality.hasResults(parsed);
            String kind = parsed.queries().isEmpty() ? (hasResults ? "RESULT" : "CONTROL") : (hasResults ? "MIXED" : "QUERY");
            String persisted = json.writeValueAsString(parsed);
            relational.replace(incoming.id(), parsed);
            for (var query : parsed.queries()) {
                var lookup = portal.lookup(query.accession());
                events.publishEvent(new MessageAuditEvent(Stage.PORTAL_QUERY_RECEIVED, incoming.id().toString(),
                        Map.of("accession", query.accession(), "portalOrderId", lookup.portalOrderId(),
                                "lookupStatus", lookup.status(), "eligible", lookup.eligible())));
            }
            events.publishEvent(new MessageAuditEvent(Stage.JSON_TRANSFORMED, incoming.id().toString(), Map.of("kind", kind, "transformed", parsed)));
            return new ProcessedMessage(kind, persisted, null,
                    !hasResults || ResultFinality.allResultsFinal(parsed));
        });
    }

    public boolean projectOne() {
        return store.projectNextInbox(incoming -> {
            try {
                // Reparse retained raw data so legacy rows use the installed field map.
                relational.replace(incoming.id(), parser.parse(incoming.rawAstm()));
                return null;
            } catch (IllegalArgumentException invalid) {
                return "Relational ASTM projection failed; inspect retained raw message and field mappings";
            }
        });
    }
}
