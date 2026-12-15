package com.phinix.middleware.delivery;

import com.phinix.middleware.results.ResultMessage;
import java.time.Instant;
import java.util.UUID;

public record ResultEnvelope(int schemaVersion, UUID eventId, String instrumentId, String kind,
                             Instant receivedAt, String sourceTimezone,
                             ResultMessage message, String rawAstm) {}
