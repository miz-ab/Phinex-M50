CREATE TABLE portal_order (
    id VARCHAR(36) PRIMARY KEY,
    accession VARCHAR(20) NOT NULL UNIQUE,
    fingerprint VARCHAR(64) NOT NULL,
    raw_json LONGTEXT NOT NULL,
    patient_id VARCHAR(16) NOT NULL,
    first_name VARCHAR(40),
    middle_name VARCHAR(40),
    last_name VARCHAR(40),
    birth_date DATE,
    sex_code VARCHAR(20),
    status VARCHAR(32) NOT NULL,
    order_processed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE portal_order_panel (
    id VARCHAR(36) PRIMARY KEY,
    portal_order_id VARCHAR(36) NOT NULL,
    ordinal INT NOT NULL,
    cms_test_id VARCHAR(100) NOT NULL,
    panel_name VARCHAR(255),
    panel_short_name VARCHAR(100),
    sample_id VARCHAR(20) NOT NULL,
    sample_tube VARCHAR(255),
    priority_code VARCHAR(1) NOT NULL,
    collected_at DATETIME(6),
    UNIQUE KEY portal_panel_ordinal(portal_order_id, ordinal),
    INDEX portal_panel_test(cms_test_id),
    CONSTRAINT portal_panel_order_fk FOREIGN KEY(portal_order_id) REFERENCES portal_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE portal_test_mapping (
    cms_test_id VARCHAR(100) PRIMARY KEY,
    lis_test_code VARCHAR(20) NOT NULL,
    specimen_type VARCHAR(20) NOT NULL,
    body_site VARCHAR(20),
    verified_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE portal_order_response (
    id VARCHAR(36) PRIMARY KEY,
    portal_order_id VARCHAR(36) NOT NULL,
    query_message_id VARCHAR(36) NOT NULL UNIQUE,
    outbound_order_id VARCHAR(100) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    acknowledged_at DATETIME(6),
    CONSTRAINT portal_response_order_fk FOREIGN KEY(portal_order_id) REFERENCES portal_order(id),
    CONSTRAINT portal_response_query_fk FOREIGN KEY(query_message_id) REFERENCES inbox_message(id),
    CONSTRAINT portal_response_outbound_fk FOREIGN KEY(outbound_order_id) REFERENCES outbound_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
