package com.phinix.middleware.audit;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.*;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class MessageAuditLoggerTest {
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final Logger logger = (Logger) LoggerFactory.getLogger(MessageAuditLogger.LOGGER_NAME);
    private final ListAppender<ILoggingEvent> capture = new ListAppender<>();
    private Level previousLevel;
    @BeforeEach void capture() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        capture.start(); logger.addAppender(capture);
    }
    @AfterEach void stop() { logger.detachAppender(capture); capture.stop(); logger.setLevel(previousLevel); }

    @Test void escapesControlCharactersAndKeepsTheCompleteMessageOnOneJsonLine() {
        var audit = new MessageAuditLogger(json, new MessageAuditProperties(true));
        String raw = "H|\\^&\r\nP|1||DEMO\rL|1|N\r";
        audit.write(MessageAuditEvent.Stage.ASTM_RECEIVED, "event-1", Map.of("rawAstm", raw));
        assertThat(capture.list).hasSize(1);
        String line = capture.list.getFirst().getFormattedMessage();
        assertThat(line).doesNotContain("\r", "\n");
        var entry = json.readTree(line);
        assertThat(entry.path("stage").asString()).isEqualTo("ASTM_RECEIVED");
        assertThat(entry.path("messageId").asString()).isEqualTo("event-1");
        assertThat(entry.path("details").path("rawAstm").asString()).isEqualTo(raw);
        assertThat(entry.path("timestamp").asString()).endsWith("Z");
    }

    @Test void disabledPayloadLoggingDoesNotEmitAnEntry() {
        var audit = new MessageAuditLogger(json, new MessageAuditProperties(false));
        audit.write(MessageAuditEvent.Stage.ASTM_RECEIVED, "event-2", Map.of("rawAstm", "H|\\^&\rL|1|N\r"));
        assertThat(capture.list).isEmpty();
    }

    @Test void destinationMetadataExcludesCredentialsQueryAndFragment() {
        assertThat(MessageAuditLogger.destination("https://user:secret@example.test:8443/results?token=secret#fragment"))
                .isEqualTo("https://example.test:8443/results");
    }
}
