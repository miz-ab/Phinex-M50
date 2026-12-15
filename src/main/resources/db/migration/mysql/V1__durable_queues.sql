-- Operational timestamps are DATETIME(6) in UTC; BD source timestamps remain raw strings.
CREATE TABLE receive_session (
    id VARCHAR(36) PRIMARY KEY,
    state VARCHAR(24) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6),
    detail VARCHAR(256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE receive_frame (
    session_id VARCHAR(36) NOT NULL,
    ordinal INTEGER NOT NULL,
    frame_number INTEGER NOT NULL,
    wire_bytes VARBINARY(247) NOT NULL,
    received_at DATETIME(6) NOT NULL,
    PRIMARY KEY (session_id, ordinal),
    CONSTRAINT frame_session_fk FOREIGN KEY (session_id) REFERENCES receive_session(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE inbox_message (
    id VARCHAR(36) PRIMARY KEY,
    instrument_id VARCHAR(100) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL UNIQUE,
    raw_astm LONGTEXT NOT NULL,
    received_at DATETIME(6) NOT NULL,
    kind VARCHAR(24) NOT NULL,
    response_order_id VARCHAR(100)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE outbound_order (
    id VARCHAR(100) PRIMARY KEY,
    fingerprint VARCHAR(64) NOT NULL,
    request_json LONGTEXT NOT NULL,
    raw_astm LONGTEXT NOT NULL,
    accession VARCHAR(20) NOT NULL,
    query_id VARCHAR(36),
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT order_query_fk FOREIGN KEY (query_id) REFERENCES inbox_message(id),
    INDEX order_accession (accession)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE delivery_job (
    id VARCHAR(36) PRIMARY KEY,
    queue_number BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    channel VARCHAR(12) NOT NULL,
    message_id VARCHAR(100) NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    locked_until DATETIME(6),
    claim_token VARCHAR(36),
    last_error VARCHAR(512),
    payload_json LONGTEXT,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY job_message (channel, message_id),
    INDEX job_ready (channel, status, next_attempt_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE delivery_attempt (
    id VARCHAR(36) PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL,
    attempt_number INTEGER NOT NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    outcome VARCHAR(32),
    detail VARCHAR(512),
    CONSTRAINT attempt_job_fk FOREIGN KEY (job_id) REFERENCES delivery_job(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
