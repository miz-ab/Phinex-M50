ALTER TABLE inbox_message ADD COLUMN relational_state VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE inbox_message ADD COLUMN relational_error VARCHAR(512);
ALTER TABLE inbox_message ADD COLUMN relational_at TIMESTAMP WITH TIME ZONE;
CREATE INDEX inbox_relational_pending ON inbox_message(processing_state,relational_state,received_at);

CREATE TABLE astm_patient (
  id VARCHAR(36) PRIMARY KEY, message_id VARCHAR(36) NOT NULL REFERENCES inbox_message(id), record_ordinal INT NOT NULL,
  patient_id VARCHAR(100), patient_name VARCHAR(255), last_name VARCHAR(255), first_name VARCHAR(255),
  middle_name VARCHAR(255), name_suffix VARCHAR(100), name_title VARCHAR(100), birth_date_raw VARCHAR(32),
  sex_code VARCHAR(40), street_address VARCHAR(255), city VARCHAR(100), state_address VARCHAR(100),
  postal_code VARCHAR(40), country VARCHAR(100), phone_number VARCHAR(100),
  admitting_physician VARCHAR(255), diagnosis VARCHAR(255), room_number VARCHAR(100),
  raw_record CLOB NOT NULL, UNIQUE(message_id,record_ordinal)
);
CREATE TABLE astm_order (
  id VARCHAR(36) PRIMARY KEY, message_id VARCHAR(36) NOT NULL REFERENCES inbox_message(id),
  patient_row_id VARCHAR(36) NOT NULL REFERENCES astm_patient(id), record_ordinal INT NOT NULL,
  accession VARCHAR(100), isolate_number VARCHAR(40), organism_code VARCHAR(100),
  test_code VARCHAR(100), consumable_sequence VARCHAR(100), priority_code VARCHAR(40),
  collected_at_raw VARCHAR(40), collected_by VARCHAR(255), received_by VARCHAR(255),
  specimen_action_code VARCHAR(100), receipt_at_raw VARCHAR(40),
  specimen_type VARCHAR(100), body_site VARCHAR(100), ordering_physician VARCHAR(255),
  ordering_physician_phone VARCHAR(100), finalized_at_raw VARCHAR(40),
  raw_record CLOB NOT NULL, UNIQUE(message_id,record_ordinal)
);
CREATE TABLE astm_result (
  id VARCHAR(36) PRIMARY KEY, message_id VARCHAR(36) NOT NULL REFERENCES inbox_message(id),
  order_row_id VARCHAR(36) NOT NULL REFERENCES astm_order(id), record_ordinal INT NOT NULL,
  result_type VARCHAR(100), consumable_sequence VARCHAR(100), antimicrobial_code VARCHAR(100),
  concentration VARCHAR(100), concentration_unit VARCHAR(100), test_status_code VARCHAR(100),
  result_value VARCHAR(255),
  result_data_1 VARCHAR(255), result_data_2 VARCHAR(255), result_data_3 VARCHAR(255),
  result_data_4 VARCHAR(255), result_data_5 VARCHAR(255), result_data_6 VARCHAR(255),
  result_data_7 VARCHAR(255), result_data_8 VARCHAR(255), final_interpretation VARCHAR(100),
  interpreted_interpretation VARCHAR(100), expert_interpretation VARCHAR(100), preliminary_final VARCHAR(40),
  started_at_raw VARCHAR(40), result_at_raw VARCHAR(40), completed_at_raw VARCHAR(40),
  instrument_type VARCHAR(100), instrument_number VARCHAR(100), instrument_location VARCHAR(100),
  media_setup_at_raw VARCHAR(40), media_assay_type VARCHAR(100), protocol_length VARCHAR(100),
  protocol_name VARCHAR(255),
  additional_result_quantity_1 VARCHAR(100), additional_result_1 VARCHAR(255),
  additional_result_quantity_2 VARCHAR(100), additional_result_2 VARCHAR(255),
  additional_result_quantity_3 VARCHAR(100), additional_result_3 VARCHAR(255),
  additional_result_quantity_4 VARCHAR(100), additional_result_4 VARCHAR(255),
  additional_result_quantity_5 VARCHAR(100), additional_result_5 VARCHAR(255),
  raw_record CLOB NOT NULL, UNIQUE(message_id,record_ordinal)
);
CREATE TABLE astm_comment (
  id VARCHAR(36) PRIMARY KEY, message_id VARCHAR(36) NOT NULL REFERENCES inbox_message(id),
  patient_row_id VARCHAR(36) REFERENCES astm_patient(id), order_row_id VARCHAR(36) REFERENCES astm_order(id),
  record_ordinal INT NOT NULL, comment_type VARCHAR(100), comment_text CLOB,
  raw_record CLOB NOT NULL, UNIQUE(message_id,record_ordinal)
);
CREATE TABLE astm_query (
  id VARCHAR(36) PRIMARY KEY, message_id VARCHAR(36) NOT NULL REFERENCES inbox_message(id), record_ordinal INT NOT NULL,
  starting_patient_id VARCHAR(100), starting_accession VARCHAR(100), starting_sequence VARCHAR(100),
  ending_patient_id VARCHAR(100), ending_accession VARCHAR(100), ending_sequence VARCHAR(100),
  test_code VARCHAR(100), test_status_code VARCHAR(100), instrument_type VARCHAR(100),
  instrument_number VARCHAR(100), result_qualifier VARCHAR(100), time_qualifier VARCHAR(100),
  starting_at_raw VARCHAR(40), ending_at_raw VARCHAR(40), information_status VARCHAR(100),
  raw_record CLOB NOT NULL, UNIQUE(message_id,record_ordinal)
);
