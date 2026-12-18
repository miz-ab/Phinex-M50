package com.phinix.middleware.results;

import com.phinix.middleware.astm.AstmDelimiters;
import com.phinix.middleware.astm.AstmRecord;
import com.phinix.middleware.astm.EpicenterFieldMap;
import com.phinix.middleware.queue.QueueModels.Inbox;
import com.phinix.middleware.queue.QueueModels.ProcessingState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the mapped clinical hierarchy from the ASTM tables for CMS delivery. */
@Repository
public class RelationalResultReader {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final EpicenterFieldMap fieldMap;

    public RelationalResultReader(JdbcTemplate jdbc, JsonMapper json, EpicenterFieldMap fieldMap) {
        this.jdbc = jdbc; this.json = json; this.fieldMap = fieldMap;
    }

    public ResultMessage read(Inbox incoming) {
        if (incoming.relationalState() != ProcessingState.READY)
            throw new IllegalStateException("Relational ASTM rows are not ready for HTTP delivery");
        // The retained JSON supplies only the header and lossless record list. Mapped
        // patient, order, result, comment and query values come from relational rows.
        ResultMessage retained = json.readValue(incoming.parsedJson(), ResultMessage.class);
        AstmDelimiters delimiters = AstmDelimiters.fromHeader(retained.records().getFirst().raw());
        String messageId = incoming.id().toString();
        Map<String, ResultMessage.Patient> patients = new LinkedHashMap<>();
        Map<String, ResultMessage.Order> orders = new LinkedHashMap<>();

        jdbc.query("SELECT * FROM astm_patient WHERE message_id=? ORDER BY record_ordinal", rs -> {
            ResultMessage.Patient patient = new ResultMessage.Patient(
                    rs.getString("patient_id"), rs.getString("patient_name"),
                    rs.getString("birth_date_raw"), rs.getString("sex_code"),
                    new ArrayList<>(), new ArrayList<>());
            patients.put(rs.getString("id"), patient);
        }, messageId);
        jdbc.query("SELECT * FROM astm_order WHERE message_id=? ORDER BY record_ordinal", rs -> {
            ResultMessage.Patient patient = patients.get(rs.getString("patient_row_id"));
            if (patient == null) throw new IllegalStateException("ASTM order has no patient row");
            String testCode = rs.getString("test_code");
            ResultMessage.Order order = new ResultMessage.Order(
                    rs.getString("accession"), rs.getString("isolate_number"),
                    rs.getString("organism_code"), testCode, rs.getString("consumable_sequence"),
                    "ISOLATE RESULT".equals(testCode), new ArrayList<>(), new ArrayList<>());
            patient.orders().add(order);
            orders.put(rs.getString("id"), order);
        }, messageId);
        jdbc.query("SELECT * FROM astm_result WHERE message_id=? ORDER BY record_ordinal", rs -> {
            ResultMessage.Order order = orders.get(rs.getString("order_row_id"));
            if (order == null) throw new IllegalStateException("ASTM result has no order row");
            String type = rs.getString("result_type");
            AstmRecord raw = AstmRecord.parse(rs.getString("raw_record"), delimiters);
            List<List<String>> data = fieldMap.rawField(raw, "result-data", delimiters);
            List<String> markers = "ID".equals(type) && !data.isEmpty()
                    ? data.getFirst().stream().skip(3).limit(5).filter(s -> !s.isBlank()).toList() : List.of();
            order.results().add(new ResultMessage.Observation(
                    type, rs.getString("consumable_sequence"), rs.getString("antimicrobial_code"),
                    rs.getString("concentration"), rs.getString("concentration_unit"),
                    rs.getString("test_status_code"), rs.getString("result_value"),
                    rs.getString("final_interpretation"), rs.getString("interpreted_interpretation"),
                    rs.getString("expert_interpretation"), rs.getString("preliminary_final"),
                    rs.getString("started_at_raw"), rs.getString("result_at_raw"),
                    rs.getString("completed_at_raw"), rs.getString("instrument_type"),
                    rs.getString("instrument_number"), rs.getString("instrument_location"), data, markers));
        }, messageId);
        jdbc.query("SELECT * FROM astm_comment WHERE message_id=? ORDER BY record_ordinal", rs -> {
            ResultMessage.Comment comment = new ResultMessage.Comment(
                    rs.getString("comment_type"), rs.getString("comment_text"));
            String orderId = rs.getString("order_row_id");
            String patientId = rs.getString("patient_row_id");
            if (orderId != null) {
                ResultMessage.Order order = orders.get(orderId);
                if (order == null) throw new IllegalStateException("ASTM comment has no order row");
                order.comments().add(comment);
            } else if (patientId != null) {
                ResultMessage.Patient patient = patients.get(patientId);
                if (patient == null) throw new IllegalStateException("ASTM comment has no patient row");
                patient.comments().add(comment);
            }
        }, messageId);
        List<ResultMessage.Query> queries = jdbc.query(
                "SELECT * FROM astm_query WHERE message_id=? ORDER BY record_ordinal",
                (rs, row) -> new ResultMessage.Query(rs.getString("starting_accession"),
                        AstmRecord.parse(rs.getString("raw_record"), delimiters).fields()), messageId);

        // A missing projection must never silently produce an empty clinical payload.
        if (patients.size() != retained.patients().size() || queries.size() != retained.queries().size()
                || orders.size() != retained.patients().stream().mapToInt(p -> p.orders().size()).sum()
                || orders.values().stream().mapToInt(o -> o.results().size()).sum()
                != retained.patients().stream().flatMap(p -> p.orders().stream()).mapToInt(o -> o.results().size()).sum())
            throw new IllegalStateException("Relational ASTM rows do not match the retained message structure");
        return new ResultMessage(retained.sender(), retained.version(), retained.messageTimestamp(),
                retained.terminationCode(), new ArrayList<>(patients.values()), queries, retained.records());
    }
}
