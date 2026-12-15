ALTER TABLE inbox_message ADD COLUMN processing_state VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE inbox_message ADD COLUMN parsed_json CLOB;
ALTER TABLE inbox_message ADD COLUMN processing_error VARCHAR(512);
ALTER TABLE inbox_message ADD COLUMN processed_at TIMESTAMP WITH TIME ZONE;
CREATE INDEX inbox_pending ON inbox_message(processing_state, received_at);
