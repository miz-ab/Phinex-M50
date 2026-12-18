package com.phinix.middleware.results;

import com.phinix.middleware.astm.AstmDelimiters;
import com.phinix.middleware.astm.AstmRecord;
import com.phinix.middleware.astm.EpicenterFieldMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Projects a parsed message into linked ASTM rows within the caller's transaction. */
@Repository
public class AstmRelationalStore {
    private final JdbcTemplate jdbc;
    private final EpicenterFieldMap fieldMap;

    public AstmRelationalStore(JdbcTemplate jdbc, EpicenterFieldMap fieldMap) {
        this.jdbc = jdbc; this.fieldMap = fieldMap;
    }

    public void replace(UUID messageId, ResultMessage parsed) {
        delete(messageId);
        List<AstmRecord> records = parsed.records();
        AstmDelimiters delimiters = AstmDelimiters.fromHeader(records.getFirst().raw());
        int patientIndex = -1, orderIndex = -1, resultIndex = -1;
        ResultMessage.Patient patient = null;
        ResultMessage.Order order = null;
        String patientRowId = null, orderRowId = null;
        for (int i = 0; i < records.size(); i++) {
            AstmRecord record = records.get(i);
            int ordinal = i + 1;
            switch (record.type()) {
                case "P" -> {
                    patient = parsed.patients().get(++patientIndex);
                    order = null; orderIndex = -1; resultIndex = -1; orderRowId = null;
                    patientRowId = UUID.randomUUID().toString();
                    insert("astm_patient", values(
                            "id", patientRowId, "message_id", messageId.toString(), "record_ordinal", ordinal,
                            "patient_id", patient.patientId(), "patient_name", patient.name(),
                            "last_name", read(record, "patient-last-name", delimiters),
                            "first_name", read(record, "patient-first-name", delimiters),
                            "middle_name", read(record, "patient-middle-name", delimiters),
                            "name_suffix", read(record, "patient-name-suffix", delimiters),
                            "name_title", read(record, "patient-name-title", delimiters),
                            "birth_date_raw", patient.birthDate(), "sex_code", patient.sex(),
                            "street_address", read(record, "patient-street", delimiters),
                            "city", read(record, "patient-city", delimiters),
                            "state_address", read(record, "patient-state", delimiters),
                            "postal_code", read(record, "patient-postal-code", delimiters),
                            "country", read(record, "patient-country", delimiters),
                            "phone_number", read(record, "patient-phone", delimiters),
                            "admitting_physician", read(record, "patient-admitting-physician", delimiters),
                            "diagnosis", read(record, "patient-diagnosis", delimiters),
                            "room_number", read(record, "patient-room", delimiters),
                            "raw_record", record.raw()));
                }
                case "O" -> {
                    order = patient.orders().get(++orderIndex);
                    resultIndex = -1;
                    orderRowId = UUID.randomUUID().toString();
                    insert("astm_order", values(
                            "id", orderRowId, "message_id", messageId.toString(),
                            "patient_row_id", patientRowId, "record_ordinal", ordinal,
                            "accession", order.accession(), "isolate_number", order.isolate(),
                            "organism_code", order.organism(), "test_code", order.testCode(),
                            "consumable_sequence", order.consumableSequence(),
                            "priority_code", read(record, "priority", delimiters),
                            "collected_at_raw", read(record, "collected-at", delimiters),
                            "collected_by", read(record, "collected-by", delimiters),
                            "received_by", read(record, "received-by", delimiters),
                            "specimen_action_code", read(record, "specimen-action", delimiters),
                            "receipt_at_raw", read(record, "receipt-at", delimiters),
                            "specimen_type", read(record, "specimen-type", delimiters),
                            "body_site", read(record, "body-site", delimiters),
                            "ordering_physician", read(record, "ordering-physician", delimiters),
                            "ordering_physician_phone", read(record, "ordering-physician-phone", delimiters),
                            "finalized_at_raw", read(record, "finalized-at", delimiters),
                            "raw_record", record.raw()));
                }
                case "R" -> {
                    ResultMessage.Observation result = order.results().get(++resultIndex);
                    Map<String, Object> values = values(
                            "id", UUID.randomUUID().toString(), "message_id", messageId.toString(),
                            "order_row_id", orderRowId, "record_ordinal", ordinal,
                            "result_type", result.type(), "consumable_sequence", result.consumableSequence(),
                            "antimicrobial_code", result.antimicrobialCode(),
                            "concentration", result.concentration(), "concentration_unit", result.concentrationUnit(),
                            "test_status_code", result.statusCode(), "result_value", result.value(),
                            "final_interpretation", result.finalInterpretation(),
                            "interpreted_interpretation", result.interpretedInterpretation(),
                            "expert_interpretation", result.expertInterpretation(),
                            "preliminary_final", result.preliminaryFinal(),
                            "started_at_raw", result.startedAt(), "result_at_raw", result.resultAt(),
                            "completed_at_raw", result.completedAt(),
                            "instrument_type", result.instrumentType(),
                            "instrument_number", result.instrumentNumber(),
                            "instrument_location", result.instrumentLocation(),
                            "media_setup_at_raw", read(record, "media-setup-at", delimiters),
                            "media_assay_type", read(record, "media-assay-type", delimiters),
                            "protocol_length", read(record, "protocol-length", delimiters),
                            "protocol_name", read(record, "protocol-name", delimiters),
                            "raw_record", record.raw());
                    for (int data = 1; data <= 8; data++)
                        values.put("result_data_" + data, read(record, "result-data-" + data, delimiters));
                    for (int additional = 1; additional <= 5; additional++) {
                        values.put("additional_result_quantity_" + additional,
                                read(record, "additional-result-quantity-" + additional, delimiters));
                        values.put("additional_result_" + additional,
                                read(record, "additional-result-" + additional, delimiters));
                    }
                    insert("astm_result", values);
                }
                case "C" -> insert("astm_comment", values(
                        "id", UUID.randomUUID().toString(), "message_id", messageId.toString(),
                        "patient_row_id", patientRowId, "order_row_id", orderRowId,
                        "record_ordinal", ordinal,
                        "comment_type", read(record, "comment-type", delimiters),
                        "comment_text", read(record, "comment-text", delimiters),
                        "raw_record", record.raw()));
                case "Q" -> insert("astm_query", values(
                        "id", UUID.randomUUID().toString(), "message_id", messageId.toString(),
                        "record_ordinal", ordinal,
                        "starting_patient_id", read(record, "query-starting-patient-id", delimiters),
                        "starting_accession", read(record, "query-accession", delimiters),
                        "starting_sequence", read(record, "query-starting-sequence", delimiters),
                        "ending_patient_id", read(record, "query-ending-patient-id", delimiters),
                        "ending_accession", read(record, "query-ending-accession", delimiters),
                        "ending_sequence", read(record, "query-ending-sequence", delimiters),
                        "test_code", read(record, "query-test-code", delimiters),
                        "test_status_code", read(record, "query-test-status", delimiters),
                        "instrument_type", read(record, "query-instrument-type", delimiters),
                        "instrument_number", read(record, "query-instrument-number", delimiters),
                        "result_qualifier", read(record, "query-result-qualifier", delimiters),
                        "time_qualifier", read(record, "query-time-qualifier", delimiters),
                        "starting_at_raw", read(record, "query-starting-at", delimiters),
                        "ending_at_raw", read(record, "query-ending-at", delimiters),
                        "information_status", read(record, "query-information-status", delimiters),
                        "raw_record", record.raw()));
                default -> { /* Header, terminator, and unknown records remain in raw ASTM/JSON. */ }
            }
        }
    }

    public void delete(UUID messageId) {
        for (String table : List.of("astm_comment", "astm_result", "astm_order", "astm_patient", "astm_query"))
            jdbc.update("DELETE FROM " + table + " WHERE message_id=?", messageId.toString());
    }

    public Map<String, Object> view(UUID messageId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("patients", rows("astm_patient", messageId));
        result.put("orders", rows("astm_order", messageId));
        result.put("results", rows("astm_result", messageId));
        result.put("comments", rows("astm_comment", messageId));
        result.put("queries", rows("astm_query", messageId));
        return result;
    }

    private List<Map<String, Object>> rows(String table, UUID messageId) {
        return jdbc.queryForList("SELECT * FROM " + table + " WHERE message_id=? ORDER BY record_ordinal", messageId.toString());
    }

    private String read(AstmRecord record, String name, AstmDelimiters delimiters) {
        return fieldMap.read(record, name, delimiters);
    }

    private void insert(String table, Map<String, Object> values) {
        String columns = String.join(",", values.keySet());
        String placeholders = values.keySet().stream().map(ignored -> "?").collect(Collectors.joining(","));
        jdbc.update("INSERT INTO " + table + "(" + columns + ") VALUES (" + placeholders + ")", values.values().toArray());
    }

    private static Map<String, Object> values(Object... entries) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) values.put((String) entries[i], entries[i + 1]);
        return values;
    }
}
