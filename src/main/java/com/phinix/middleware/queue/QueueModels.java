package com.phinix.middleware.queue;

import java.time.Instant;
import java.util.UUID;

public final class QueueModels {
    private QueueModels() {}
    public enum Channel { HTTP, SERIAL }
    public enum Status { QUEUED, PROCESSING, RETRY, DELIVERED, HANDLED_LOCALLY, WITHHELD_PRELIMINARY, TRANSPORT_ACKNOWLEDGED, REVIEW }
    public enum ProcessingState { PENDING, READY, REVIEW }
    public record Job(UUID id, Channel channel, String messageId, Status status, int attempts,
                      Instant nextAttemptAt, String lastError, Instant createdAt, Instant updatedAt,
                      @com.fasterxml.jackson.annotation.JsonIgnore UUID claimToken) {}
    public record Inbox(UUID id, String instrumentId, String rawAstm, Instant receivedAt, String kind, String responseOrderId,
                        ProcessingState processingState, String parsedJson, String processingError, Instant processedAt,
                        ProcessingState relationalState, String relationalError, Instant relationalAt) {}
    public record ProcessedMessage(String kind, String parsedJson, String error, boolean readyForHttp) {
        public ProcessedMessage(String kind, String parsedJson, String error) {
            this(kind, parsedJson, error, true);
        }
    }
    public record Order(String id, String fingerprint, String requestJson, String rawAstm, String accession,
                        UUID queryId, Instant createdAt) {}
    public record Attempt(UUID id, int number, Instant startedAt, Instant finishedAt, String outcome, String detail) {}
}
