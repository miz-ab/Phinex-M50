-- Parsing is durable and independent of whether an HTTP destination is configured.
ALTER TABLE inbox_message
    ADD COLUMN processing_state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN parsed_json LONGTEXT,
    ADD COLUMN processing_error VARCHAR(512),
    ADD COLUMN processed_at DATETIME(6);
CREATE INDEX inbox_pending ON inbox_message(processing_state, received_at);
