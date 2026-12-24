package com.phinix.middleware.audit;

import com.phinix.middleware.queue.QueueModels.Job;
import java.util.LinkedHashMap;
import java.util.Map;

/** Publish within a database transaction; file output is deferred until the commit succeeds. */
public record MessageAuditEvent(Stage stage, String messageId, Map<String, Object> details) {
    public enum Stage {
        ASTM_RECEIVED,
        JSON_TRANSFORMED,
        JSON_TRANSFORM_FAILED,
        RESULT_WITHHELD_PRELIMINARY,
        HTTP_SEND_ATTEMPT,
        HTTP_RESPONSE,
        HTTP_SEND_FAILED,
        ORDER_JSON_RECEIVED,
        ORDER_ASTM_GENERATED,
        PORTAL_ORDER_STORED,
        PORTAL_ORDER_DUPLICATE,
        PORTAL_MAPPING_VERIFIED,
        PORTAL_QUERY_RECEIVED,
        PORTAL_QUERY_MATCHED,
        PORTAL_TEST_TRANSMISSION_CHANGED,
        ASTM_SEND_ATTEMPT,
        DELIVERY_STATE_CHANGED,
        JOB_REQUEUED
    }
    public static Map<String, Object> jobDetails(Job job) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("jobId", job.id());
        fields.put("channel", job.channel());
        fields.put("attempt", job.attempts());
        if (job.claimToken() != null) fields.put("attemptId", job.claimToken());
        return fields;
    }
}
