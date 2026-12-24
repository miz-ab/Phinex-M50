package com.phinix.middleware.queue;

import com.phinix.middleware.astm.AstmFrameCodec;
import com.phinix.middleware.astm.ReceiveJournal;
import com.phinix.middleware.audit.MessageAuditEvent;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.config.MiddlewareProperties;
import com.phinix.middleware.shared.ApiFailure;
import com.phinix.middleware.shared.Hashing;
import com.phinix.middleware.results.AstmRelationalStore;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.function.Function;

import static com.phinix.middleware.queue.QueueModels.*;

@Repository
@DependsOnDatabaseInitialization
public class QueueStore implements ReceiveJournal {
    private static final String PRELIMINARY_REASON = "Preliminary result retained; every result record must be F before CMS delivery";
    private final JdbcTemplate jdbc;
    private final MiddlewareProperties properties;
    private final DatabaseInstanceGuard instanceGuard;
    private final ApplicationEventPublisher events;
    private final AstmRelationalStore relational;
    public QueueStore(JdbcTemplate jdbc, MiddlewareProperties properties, DatabaseInstanceGuard instanceGuard,
                      ApplicationEventPublisher events, AstmRelationalStore relational) {
        this.jdbc = jdbc; this.properties = properties; this.instanceGuard = instanceGuard; this.events = events;
        this.relational = relational;
    }

    @PostConstruct
    void recover() {
        instanceGuard.assertOwned();
        var now = now();
        // The MySQL advisory lock prevents a second process from recovering active work.
        jdbc.update("UPDATE delivery_attempt SET finished_at=?, outcome='INTERRUPTED', detail='Process stopped before outcome was recorded' WHERE finished_at IS NULL", now);
        jdbc.update("UPDATE delivery_job SET status='RETRY', locked_until=NULL, claim_token=NULL, next_attempt_at=?, updated_at=?, last_error='Interrupted delivery; prior remote receipt may be uncertain' WHERE status='PROCESSING'", now, now);
        jdbc.update("UPDATE receive_session SET state='INTERRUPTED', ended_at=?, detail='Partial session retained; awaiting whole-message retransmission' WHERE state='OPEN'", now);
    }

    @Override
    public UUID begin() {
        instanceGuard.assertOwned();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO receive_session(id,state,started_at) VALUES (?,'OPEN',?)", id.toString(), now());
        return id;
    }

    @Override
    @Transactional
    public void append(UUID sessionId, int ordinal, AstmFrameCodec.Frame frame, String completeMessage) {
        instanceGuard.assertOwned();
        var now = now();
        jdbc.update("INSERT INTO receive_frame(session_id,ordinal,frame_number,wire_bytes,received_at) VALUES (?,?,?,?,?)",
                sessionId.toString(), ordinal, frame.number(), frame.wire(), now);
        if (completeMessage != null) {
            String normalized = completeMessage.replace("\r\n", "\r");
            String fingerprint = Hashing.sha256(properties.instrumentId() + "\n" + normalized);
            List<String> existing = jdbc.queryForList("SELECT id FROM inbox_message WHERE fingerprint=?", String.class, fingerprint);
            UUID messageId;
            if (existing.isEmpty()) {
                UUID id = UUID.randomUUID();
                messageId = id;
                boolean query = normalized.lines().anyMatch(s -> s.startsWith("Q"));
                // Classification is refined by independent local processing before HTTP delivery.
                String kind = query ? "QUERY" : "RESULT";
                jdbc.update("INSERT INTO inbox_message(id,instrument_id,fingerprint,raw_astm,received_at,kind) VALUES (?,?,?,?,?,?)",
                        id.toString(), properties.instrumentId(), fingerprint, completeMessage, now, kind);
                enqueue(Channel.HTTP, id.toString());
            } else messageId = UUID.fromString(existing.getFirst());
            events.publishEvent(new MessageAuditEvent(Stage.ASTM_RECEIVED, messageId.toString(), Map.of(
                    "instrumentId", properties.instrumentId(), "sessionId", sessionId,
                    "duplicate", !existing.isEmpty(), "rawAstm", completeMessage)));
        }
    }

    @Override
    public void end(UUID sessionId, boolean complete, String detail) {
        instanceGuard.assertOwned();
        jdbc.update("UPDATE receive_session SET state=?, ended_at=?, detail=? WHERE id=?",
                complete ? "COMPLETE" : "ABORTED", now(), limit(detail, 256), sessionId.toString());
    }

    @Transactional
    public Order insertOrder(String id, String fingerprint, String json, String astm, String accession, UUID queryId) {
        instanceGuard.assertOwned();
        if (queryId != null) {
            Inbox query = inbox(queryId);
            if (!"QUERY".equals(query.kind())) throw new ApiFailure(HttpStatus.CONFLICT, "Referenced message is not a query");
            if (query.responseOrderId() != null) throw new ApiFailure(HttpStatus.CONFLICT, "Query already has a queued response");
            int claimed = jdbc.update("UPDATE inbox_message SET response_order_id=? WHERE id=? AND response_order_id IS NULL", id, queryId.toString());
            if (claimed != 1) throw new ApiFailure(HttpStatus.CONFLICT, "Query response was queued concurrently");
        }
        jdbc.update("INSERT INTO outbound_order(id,fingerprint,request_json,raw_astm,accession,query_id,created_at) VALUES (?,?,?,?,?,?,?)",
                id, fingerprint, json, astm, accession, queryId == null ? null : queryId.toString(), now());
        enqueue(Channel.SERIAL, id);
        events.publishEvent(new MessageAuditEvent(Stage.ORDER_JSON_RECEIVED, id, Map.of("requestJson", json)));
        events.publishEvent(new MessageAuditEvent(Stage.ORDER_ASTM_GENERATED, id, Map.of("rawAstm", astm)));
        return order(id);
    }

    private void enqueue(Channel channel, String messageId) {
        var now = now();
        jdbc.update("INSERT INTO delivery_job(id,channel,message_id,status,attempts,next_attempt_at,created_at,updated_at) VALUES (?,?,?,'QUEUED',0,?,?,?)",
                UUID.randomUUID().toString(), channel.name(), messageId, now, now, now);
    }

    /** A crash rolls back the transformation; the original raw message remains PENDING. */
    @Transactional
    public boolean processNextInbox(Function<Inbox, ProcessedMessage> transform) {
        instanceGuard.assertOwned();
        var pending = jdbc.query("SELECT * FROM inbox_message WHERE processing_state='PENDING' ORDER BY received_at,id LIMIT 1 FOR UPDATE SKIP LOCKED", INBOX_MAPPER);
        if (pending.isEmpty()) return false;
        Inbox incoming = pending.getFirst();
        ProcessedMessage processed = transform.apply(incoming);
        boolean valid = processed.error() == null;
        jdbc.update("UPDATE inbox_message SET processing_state=?,kind=?,parsed_json=?,processing_error=?,processed_at=?,relational_state=?,relational_error=?,relational_at=? WHERE id=?",
                valid ? "READY" : "REVIEW", processed.kind(), processed.parsedJson(), limit(processed.error(), 512), now(),
                valid ? "READY" : "REVIEW", valid ? null : limit(processed.error(), 512), valid ? now() : null,
                incoming.id().toString());
        if (!valid) {
            // Already delivered legacy messages must never be automatically replayed or relabelled.
            jdbc.update("UPDATE delivery_job SET status='REVIEW',last_error=?,updated_at=? WHERE channel='HTTP' AND message_id=? AND status IN ('QUEUED','RETRY')",
                    limit(processed.error(), 512), now(), incoming.id().toString());
        } else if (!processed.readyForHttp()) {
            jdbc.update("UPDATE delivery_job SET status='WITHHELD_PRELIMINARY',last_error=?,updated_at=? WHERE channel='HTTP' AND message_id=? AND status IN ('QUEUED','RETRY')",
                    PRELIMINARY_REASON, now(), incoming.id().toString());
            events.publishEvent(new MessageAuditEvent(Stage.RESULT_WITHHELD_PRELIMINARY, incoming.id().toString(),
                    Map.of("reason", PRELIMINARY_REASON)));
        }
        return true;
    }

    /** Backfills messages parsed before the relational tables existed, without replaying HTTP. */
    @Transactional
    public boolean projectNextInbox(Function<Inbox, String> projector) {
        instanceGuard.assertOwned();
        var pending = jdbc.query("SELECT * FROM inbox_message WHERE processing_state='READY' AND relational_state='PENDING' ORDER BY received_at,id LIMIT 1 FOR UPDATE SKIP LOCKED", INBOX_MAPPER);
        if (pending.isEmpty()) return false;
        Inbox incoming = pending.getFirst();
        String error = projector.apply(incoming);
        jdbc.update("UPDATE inbox_message SET relational_state=?,relational_error=?,relational_at=? WHERE id=?",
                error == null ? "READY" : "REVIEW", limit(error, 512), error == null ? now() : null,
                incoming.id().toString());
        return true;
    }

    @Transactional
    public Optional<Job> claim(Channel channel) {
        instanceGuard.assertOwned();
        var now = now();
        // Only HTTP jobs can expire while running; serial is exclusively owned by one actor.
        List<Job> candidates;
        if (channel == Channel.SERIAL) {
            // An older unacknowledged order for the same accession must not be overtaken.
            // REVIEW intentionally blocks that accession until the earlier order is resolved.
            candidates = jdbc.query("""
                    SELECT j.* FROM delivery_job j
                    JOIN outbound_order o ON o.id=j.message_id
                    WHERE j.channel='SERIAL' AND j.status IN ('QUEUED','RETRY') AND j.next_attempt_at<=?
                    AND NOT EXISTS (
                        SELECT 1 FROM delivery_job earlier
                        JOIN outbound_order prior_order ON prior_order.id=earlier.message_id
                        WHERE earlier.channel='SERIAL' AND prior_order.accession=o.accession
                        AND earlier.queue_number<j.queue_number
                        AND earlier.status IN ('QUEUED','RETRY','PROCESSING','REVIEW')
                    ) ORDER BY j.queue_number LIMIT 1
                    """, JOB_MAPPER, now);
        } else {
            candidates = jdbc.query("SELECT j.* FROM delivery_job j JOIN inbox_message i ON i.id=j.message_id WHERE j.channel='HTTP' AND i.processing_state='READY' AND i.relational_state='READY' AND ((j.status IN ('QUEUED','RETRY') AND j.next_attempt_at<=?) OR (j.status='PROCESSING' AND j.locked_until<?)) ORDER BY j.next_attempt_at,j.queue_number LIMIT 1",
                    JOB_MAPPER, now, now);
        }
        if (candidates.isEmpty()) return Optional.empty();
        Job job = candidates.getFirst();
        if (channel == Channel.HTTP) {
            // Same lock order as processing/reprocessing: inbox first, then delivery job.
            String[] states = jdbc.queryForObject("SELECT processing_state,relational_state FROM inbox_message WHERE id=? FOR UPDATE",
                    (rs, row) -> new String[] {rs.getString(1), rs.getString(2)}, job.messageId());
            if (!"READY".equals(states[0]) || !"READY".equals(states[1]))
                return Optional.empty();
        }
        if (job.attempts() >= properties.queue().maxAttempts()) {
            jdbc.update("UPDATE delivery_job SET status='REVIEW', locked_until=NULL, claim_token=NULL, updated_at=?, last_error='Maximum delivery attempts reached' WHERE id=?", now, job.id().toString());
            jdbc.update("UPDATE delivery_attempt SET finished_at=?,outcome='EXHAUSTED',detail='Maximum delivery attempts reached after interrupted ownership' WHERE job_id=? AND finished_at IS NULL", now, job.id().toString());
            return Optional.empty();
        }
        String claimToken = UUID.randomUUID().toString();
        int updated = jdbc.update("UPDATE delivery_job SET status='PROCESSING',attempts=attempts+1,locked_until=?,claim_token=?,updated_at=? WHERE id=? AND attempts=? AND status=?",
                now.plus(properties.queue().lease()), claimToken, now, job.id().toString(), job.attempts(), job.status().name());
        if (updated != 1) return Optional.empty();
        jdbc.update("UPDATE delivery_attempt SET finished_at=?,outcome='EXPIRED',detail='HTTP worker lease expired' WHERE job_id=? AND finished_at IS NULL", now, job.id().toString());
        jdbc.update("INSERT INTO delivery_attempt(id,job_id,attempt_number,started_at) VALUES (?,?,?,?)",
                UUID.randomUUID().toString(), job.id().toString(), job.attempts() + 1, now);
        return Optional.of(job(job.id()));
    }

    @Transactional
    public void prepareHttpPayload(Job job, String payload) {
        instanceGuard.assertOwned();
        int updated = jdbc.update("UPDATE delivery_job SET payload_json=?,updated_at=? WHERE id=? AND channel='HTTP' AND status='PROCESSING' AND claim_token=?",
                payload, now(), job.id().toString(), job.claimToken() == null ? null : job.claimToken().toString());
        if (updated != 1) throw new IllegalStateException("Delivery ownership changed before payload was stored");
    }

    @Transactional
    public void succeed(Job job, String payload) {
        finish(job, job.channel() == Channel.SERIAL ? Status.TRANSPORT_ACKNOWLEDGED : Status.DELIVERED, null, payload, Instant.now());
    }

    @Transactional
    public void handledLocally(Job job) {
        if (job.channel() != Channel.HTTP) throw new IllegalArgumentException("Only HTTP query jobs can be handled locally");
        finish(job, Status.HANDLED_LOCALLY, null, null, Instant.now());
    }

    @Transactional
    public void withholdPreliminary(Job job) {
        if (job.channel() != Channel.HTTP) throw new IllegalArgumentException("Only HTTP results can be withheld");
        finish(job, Status.WITHHELD_PRELIMINARY, PRELIMINARY_REASON, null, Instant.now());
        events.publishEvent(new MessageAuditEvent(Stage.RESULT_WITHHELD_PRELIMINARY, job.messageId(),
                Map.of("reason", PRELIMINARY_REASON)));
    }

    @Transactional
    public void fail(Job job, boolean permanent, String error, String payload) {
        boolean exhausted = job.attempts() >= properties.queue().maxAttempts();
        long factor = 1L << Math.min(20, Math.max(0, job.attempts() - 1));
        Duration delay = properties.queue().retryInitial().multipliedBy(factor);
        if (delay.compareTo(properties.queue().retryMax()) > 0) delay = properties.queue().retryMax();
        finish(job, permanent || exhausted ? Status.REVIEW : Status.RETRY, error, payload, Instant.now().plus(delay));
    }

    private void finish(Job job, Status status, String detail, String payload, Instant next) {
        instanceGuard.assertOwned();
        int updated = jdbc.update("UPDATE delivery_job SET status=?,last_error=?,payload_json=COALESCE(?,payload_json),next_attempt_at=?,locked_until=NULL,claim_token=NULL,updated_at=? WHERE id=? AND status='PROCESSING' AND attempts=? AND claim_token=?",
                status.name(), limit(detail, 512), payload, at(next), now(), job.id().toString(), job.attempts(), job.claimToken() == null ? null : job.claimToken().toString());
        if (updated != 1) throw new IllegalStateException("Delivery ownership changed");
        jdbc.update("UPDATE delivery_attempt SET finished_at=?,outcome=?,detail=? WHERE job_id=? AND attempt_number=? AND finished_at IS NULL",
                now(), status.name(), limit(detail, 512), job.id().toString(), job.attempts());
        if (job.channel() == Channel.SERIAL) {
            jdbc.update("UPDATE portal_order_response SET status=?,acknowledged_at=? WHERE outbound_order_id=?",
                    status.name(), status == Status.TRANSPORT_ACKNOWLEDGED ? now() : null, job.messageId());
            if (status == Status.TRANSPORT_ACKNOWLEDGED)
                jdbc.update("UPDATE portal_order SET order_processed=TRUE,status='ACKNOWLEDGED',updated_at=? WHERE id IN (SELECT portal_order_id FROM portal_order_response WHERE outbound_order_id=?)",
                        now(), job.messageId());
        }
        var audit = MessageAuditEvent.jobDetails(job);
        audit.put("status", status);
        audit.put("nextAttemptAt", next);
        if (detail != null) audit.put("error", detail);
        events.publishEvent(new MessageAuditEvent(Stage.DELIVERY_STATE_CHANGED, job.messageId(), audit));
    }

    @Transactional
    public Job requeue(UUID id, boolean allowDuplicate) {
        instanceGuard.assertOwned();
        Job current = job(id);
        if (current.channel() == Channel.HTTP) {
            jdbc.queryForObject("SELECT id FROM inbox_message WHERE id=? FOR UPDATE", String.class, current.messageId());
            current = jdbc.queryForObject("SELECT * FROM delivery_job WHERE id=? FOR UPDATE", JOB_MAPPER, id.toString());
        }
        if (current.status() == Status.PROCESSING) throw new ApiFailure(HttpStatus.CONFLICT, "A worker currently owns this message");
        if ((current.status() == Status.DELIVERED || current.status() == Status.HANDLED_LOCALLY || current.status() == Status.TRANSPORT_ACKNOWLEDGED) && !allowDuplicate)
            throw new ApiFailure(HttpStatus.CONFLICT, "Already delivered; allowDuplicate=true is required for intentional replay");
        // Attempt numbers restart for the new manual cycle; immutable attempt IDs/history remain.
        int updated = jdbc.update("UPDATE delivery_job SET status='QUEUED', attempts=0,next_attempt_at=?,locked_until=NULL,claim_token=NULL,last_error=NULL,updated_at=? WHERE id=? AND status=?",
                now(), now(), id.toString(), current.status().name());
        if (updated != 1) throw new ApiFailure(HttpStatus.CONFLICT, "Job state changed while requesting replay");
        if (current.channel() == Channel.SERIAL)
            jdbc.update("UPDATE portal_order_response SET status='QUEUED',acknowledged_at=NULL WHERE outbound_order_id=?", current.messageId());
        if (current.channel() == Channel.HTTP) {
            relational.delete(UUID.fromString(current.messageId()));
            jdbc.update("UPDATE inbox_message SET processing_state='PENDING',parsed_json=NULL,processing_error=NULL,processed_at=NULL,relational_state='PENDING',relational_error=NULL,relational_at=NULL WHERE id=?", current.messageId());
            jdbc.update("UPDATE delivery_job SET payload_json=NULL WHERE id=?", id.toString());
        }
        var audit = MessageAuditEvent.jobDetails(current);
        audit.put("allowDuplicate", allowDuplicate);
        events.publishEvent(new MessageAuditEvent(Stage.JOB_REQUEUED, current.messageId(), audit));
        return job(id);
    }

    public Optional<Order> findOrder(String id) { return jdbc.query("SELECT * FROM outbound_order WHERE id=?", ORDER_MAPPER, id).stream().findFirst(); }
    public Order order(String id) { return findOrder(id).orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "Order not found")); }
    public Inbox inbox(UUID id) { return jdbc.query("SELECT * FROM inbox_message WHERE id=?", INBOX_MAPPER, id.toString()).stream().findFirst().orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "Message not found")); }
    public Job job(UUID id) { return jdbc.query("SELECT * FROM delivery_job WHERE id=?", JOB_MAPPER, id.toString()).stream().findFirst().orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "Job not found")); }
    public Job jobFor(Channel channel, String messageId) { return jdbc.query("SELECT * FROM delivery_job WHERE channel=? AND message_id=?", JOB_MAPPER, channel.name(), messageId).stream().findFirst().orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "Job not found")); }
    public Optional<String> httpPayload(UUID id) {
        job(id);
        return Optional.ofNullable(jdbc.queryForObject("SELECT payload_json FROM delivery_job WHERE id=?", String.class, id.toString()));
    }
    public List<Job> jobs(Channel channel, int limit) { return jdbc.query("SELECT * FROM delivery_job WHERE channel=? ORDER BY created_at DESC LIMIT ?", JOB_MAPPER, channel.name(), limit); }
    public List<Attempt> attempts(UUID id) {
        job(id);
        return jdbc.query("SELECT * FROM delivery_attempt WHERE job_id=? ORDER BY started_at", (rs, row) -> new Attempt(UUID.fromString(rs.getString("id")), rs.getInt("attempt_number"), instant(rs,"started_at"), instant(rs,"finished_at"), rs.getString("outcome"), rs.getString("detail")), id.toString());
    }
    public Map<String, Long> counts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT channel,status,COUNT(*) AS total FROM delivery_job GROUP BY channel,status", rs -> { counts.put(rs.getString("channel") + ":" + rs.getString("status"), rs.getLong("total")); });
        return counts;
    }
    private static String limit(String value, int length) { return value == null ? null : value.substring(0, Math.min(length, value.length())); }
    // Match DATETIME(6) precision so rounding cannot make an immediately queued job future-dated.
    private static LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS); }
    private static LocalDateTime at(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS); }
    private static Instant instant(ResultSet rs, String column) throws SQLException { var value = rs.getObject(column, LocalDateTime.class); return value == null ? null : value.toInstant(ZoneOffset.UTC); }
    private static final RowMapper<Job> JOB_MAPPER = (rs, row) -> new Job(UUID.fromString(rs.getString("id")), Channel.valueOf(rs.getString("channel")), rs.getString("message_id"), Status.valueOf(rs.getString("status")), rs.getInt("attempts"), instant(rs,"next_attempt_at"), rs.getString("last_error"), instant(rs,"created_at"), instant(rs,"updated_at"), rs.getString("claim_token") == null ? null : UUID.fromString(rs.getString("claim_token")));
    private static final RowMapper<Inbox> INBOX_MAPPER = (rs, row) -> new Inbox(UUID.fromString(rs.getString("id")), rs.getString("instrument_id"), rs.getString("raw_astm"), instant(rs,"received_at"), rs.getString("kind"), rs.getString("response_order_id"), ProcessingState.valueOf(rs.getString("processing_state")), rs.getString("parsed_json"), rs.getString("processing_error"), instant(rs,"processed_at"), ProcessingState.valueOf(rs.getString("relational_state")), rs.getString("relational_error"), instant(rs,"relational_at"));
    private static final RowMapper<Order> ORDER_MAPPER = (rs, row) -> new Order(rs.getString("id"), rs.getString("fingerprint"), rs.getString("request_json"), rs.getString("raw_astm"), rs.getString("accession"), rs.getString("query_id") == null ? null : UUID.fromString(rs.getString("query_id")), instant(rs,"created_at"));
}
