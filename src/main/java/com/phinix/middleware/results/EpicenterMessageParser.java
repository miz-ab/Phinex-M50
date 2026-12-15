package com.phinix.middleware.results;

import com.phinix.middleware.astm.*;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class EpicenterMessageParser {
    private final EpicenterFieldMap map;
    public EpicenterMessageParser(EpicenterFieldMap map) { this.map = map; }

    public ResultMessage parse(String raw) {
        String normalized = raw.replace("\r\n", "\r");
        if (!normalized.endsWith("\r") || normalized.indexOf('\n') >= 0)
            throw new IllegalArgumentException("ASTM records must end with CR or CRLF");
        String[] lines = normalized.split("\r");
        if (lines.length < 2) throw new IllegalArgumentException("Incomplete ASTM message");
        AstmDelimiters d = AstmDelimiters.fromHeader(lines[0]);
        List<AstmRecord> records = Arrays.stream(lines).map(line -> AstmRecord.parse(line, d)).toList();
        if (!records.getFirst().type().equals("H") || !records.getLast().type().equals("L"))
            throw new IllegalArgumentException("ASTM message must be bounded by H and L records");
        List<ResultMessage.Patient> patients = new ArrayList<>();
        List<ResultMessage.Query> queries = new ArrayList<>();
        ResultMessage.Patient patient = null;
        ResultMessage.Order order = null;
        for (int i = 1; i < records.size() - 1; i++) {
            AstmRecord record = records.get(i);
            switch (record.type()) {
                case "H", "L" -> throw new IllegalArgumentException("Nested H/L record");
                case "P" -> {
                    String lastName = read(record, "patient-last-name", d);
                    String firstName = read(record, "patient-first-name", d);
                    String name = firstName.isEmpty() ? lastName : lastName.isEmpty() ? firstName : lastName + " " + firstName;
                    patient = new ResultMessage.Patient(read(record, "patient-id", d), name,
                            read(record, "patient-birth-date", d), read(record, "patient-sex", d), new ArrayList<>(), new ArrayList<>());
                    patients.add(patient);
                    order = null;
                }
                case "O" -> {
                    if (patient == null) throw new IllegalArgumentException("Order has no parent patient record");
                    String test = read(record, "test-code", d);
                    order = new ResultMessage.Order(read(record, "accession", d), read(record, "isolate", d),
                            read(record, "organism", d), test, read(record, "order-sequence", d),
                            "ISOLATE RESULT".equals(test), new ArrayList<>(), new ArrayList<>());
                    patient.orders().add(order);
                }
                case "R" -> {
                    if (order == null) throw new IllegalArgumentException("Result has no parent order record");
                    order.results().add(observation(record, d));
                }
                case "C" -> {
                    var comment = new ResultMessage.Comment(read(record, "comment-type", d), read(record, "comment-text", d));
                    if (order != null) order.comments().add(comment);
                    else if (patient != null) patient.comments().add(comment);
                    // Unassociated comments remain in the lossless records list.
                }
                case "Q" -> queries.add(new ResultMessage.Query(read(record, "query-accession", d), record.fields()));
                default -> { /* Preserve manufacturer/scientific/unknown records verbatim. */ }
            }
        }
        AstmRecord header = records.getFirst();
        return new ResultMessage(header.field(5).trim(), header.field(13).trim(), header.field(14).trim(),
                records.getLast().field(3).trim(), patients, queries, records);
    }

    private ResultMessage.Observation observation(AstmRecord r, AstmDelimiters d) {
        String type = read(r, "result-type", d);
        boolean ast = Set.of("AST", "AST_MIC", "AST_DIA").contains(type);
        List<List<String>> data = map.rawField(r, "result-data", d);
        List<String> markers = "ID".equals(type) && !data.isEmpty()
                ? data.getFirst().stream().skip(3).limit(5).filter(s -> !s.isBlank()).toList() : List.of();
        return new ResultMessage.Observation(type, read(r, "result-sequence", d), read(r, "antimicrobial", d),
                read(r, "concentration", d), read(r, "concentration-unit", d), read(r, "result-status", d),
                read(r, "result-value", d), ast ? read(r, "final-interpretation", d) : null,
                ast ? read(r, "interpreted-interpretation", d) : null, ast ? read(r, "expert-interpretation", d) : null,
                read(r, "preliminary-final", d), read(r, "started-at", d), read(r, "result-at", d), read(r, "completed-at", d),
                read(r, "instrument-type", d), read(r, "instrument-number", d), read(r, "instrument-location", d), data, markers);
    }
    private String read(AstmRecord r, String name, AstmDelimiters d) { return map.read(r, name, d); }
}
