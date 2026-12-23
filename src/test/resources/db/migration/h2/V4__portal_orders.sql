CREATE TABLE portal_order (
 id VARCHAR(36) PRIMARY KEY, accession VARCHAR(20) NOT NULL UNIQUE,
 fingerprint VARCHAR(64) NOT NULL, raw_json CLOB NOT NULL,
 patient_id VARCHAR(16) NOT NULL, first_name VARCHAR(40), middle_name VARCHAR(40),
 last_name VARCHAR(40), birth_date DATE, sex_code VARCHAR(20),
 status VARCHAR(32) NOT NULL, order_processed BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE portal_order_panel (
 id VARCHAR(36) PRIMARY KEY, portal_order_id VARCHAR(36) NOT NULL REFERENCES portal_order(id),
 ordinal INT NOT NULL, cms_test_id VARCHAR(100) NOT NULL,
 panel_name VARCHAR(255), panel_short_name VARCHAR(100),
 sample_id VARCHAR(20) NOT NULL, sample_tube VARCHAR(255),
 priority_code VARCHAR(1) NOT NULL, collected_at TIMESTAMP WITH TIME ZONE,
 UNIQUE(portal_order_id,ordinal)
);
CREATE INDEX portal_panel_test ON portal_order_panel(cms_test_id);
CREATE TABLE portal_test_mapping (
 cms_test_id VARCHAR(100) PRIMARY KEY, lis_test_code VARCHAR(20) NOT NULL,
 specimen_type VARCHAR(20) NOT NULL, body_site VARCHAR(20),
 verified_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE portal_order_response (
 id VARCHAR(36) PRIMARY KEY, portal_order_id VARCHAR(36) NOT NULL REFERENCES portal_order(id),
 query_message_id VARCHAR(36) NOT NULL UNIQUE REFERENCES inbox_message(id),
 outbound_order_id VARCHAR(100) NOT NULL UNIQUE REFERENCES outbound_order(id),
 status VARCHAR(32) NOT NULL, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
 acknowledged_at TIMESTAMP WITH TIME ZONE
);
