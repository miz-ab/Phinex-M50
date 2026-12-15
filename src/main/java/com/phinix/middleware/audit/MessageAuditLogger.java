package com.phinix.middleware.audit;

import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.queue.QueueModels.Job;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Full payloads are routed exclusively to the dedicated, non-additive JSON-lines logger. */
@Component
public class MessageAuditLogger {
    public static final String LOGGER_NAME = "MESSAGE_AUDIT";
    private static final Logger messages = LoggerFactory.getLogger(LOGGER_NAME);
    private static final Logger operational = LoggerFactory.getLogger(MessageAuditLogger.class);
    private final JsonMapper json;
    private final MessageAuditProperties properties;

    public MessageAuditLogger(JsonMapper json, MessageAuditProperties properties) {
        this.json = json; this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void committed(MessageAuditEvent event) {
        write(event.stage(), event.messageId(), event.details());
    }

    public void write(Stage stage, String messageId, Map<String, Object> details) {
        if (!properties.enabled()) return;
        try {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("timestamp", Instant.now().toString());
            entry.put("stage", stage);
            entry.put("messageId", messageId);
            entry.put("details", details);
            // Jackson escapes CR/LF/control characters: every entry remains one JSON line.
            messages.info(json.writeValueAsString(entry));
        } catch (RuntimeException failure) {
            // A diagnostic logging failure must not undo accepted data or mark delivery successful.
            operational.error("Could not serialize message audit entry ({})", failure.getClass().getSimpleName());
        }
    }

    public void job(Stage stage, Job job, Map<String, Object> extra) {
        var details = MessageAuditEvent.jobDetails(job);
        details.putAll(extra);
        write(stage, job.messageId(), details);
    }

    public static String destination(String url) {
        try {
            URI uri = URI.create(url);
            // Query parameters can carry credentials; log only scheme/host/port/path.
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null).toString();
        } catch (IllegalArgumentException | URISyntaxException invalid) { return "<invalid destination>"; }
    }
}
