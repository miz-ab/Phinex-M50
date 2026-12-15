-- Original H2 schema retained solely for isolated tests and restart fixtures.
CREATE TABLE receive_session (
    id VARCHAR(36) PRIMARY KEY,
    state VARCHAR(24) NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    ended_at TIMESTAMP WITH TIME ZONE,
    detail VARCHAR(256)
);

CREATE TABLE receive_frame (
    session_id VARCHAR(36) NOT NULL REFERENCES receive_session(id),
    ordinal INTEGER NOT NULL,
    frame_number INTEGER NOT NULL,
    wire_bytes VARBINARY(247) NOT NULL,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (session_id, ordinal)
);

CREATE TABLE inbox_message (
    id VARCHAR(36) PRIMARY KEY,
    instrument_id VARCHAR(100) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL UNIQUE,
    raw_astm CLOB NOT NULL,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    kind VARCHAR(24) NOT NULL,
    response_order_id VARCHAR(100)
);

CREATE TABLE outbound_order (
    id VARCHAR(100) PRIMARY KEY,
    fingerprint VARCHAR(64) NOT NULL,
    request_json CLOB NOT NULL,
    raw_astm CLOB NOT NULL,
    accession VARCHAR(20) NOT NULL,
    query_id VARCHAR(36) REFERENCES inbox_message(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE delivery_job (
    id VARCHAR(36) PRIMARY KEY,
    queue_number BIGINT GENERATED ALWAYS AS IDENTITY NOT NULL UNIQUE,
    channel VARCHAR(12) NOT NULL,
    message_id VARCHAR(100) NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    locked_until TIMESTAMP WITH TIME ZONE,
    claim_token VARCHAR(36),
    last_error VARCHAR(512),
    payload_json CLOB,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (channel, message_id)
);
CREATE INDEX job_ready ON delivery_job(channel, status, next_attempt_at);
CREATE INDEX order_accession ON outbound_order(accession);

CREATE TABLE delivery_attempt (
    id VARCHAR(36) PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL REFERENCES delivery_job(id),
    attempt_number INTEGER NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE,
    outcome VARCHAR(32),
    detail VARCHAR(512)
);
