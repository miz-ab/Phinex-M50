package com.phinix.middleware.orders;

import com.phinix.middleware.astm.EpicenterFieldMap;
import com.phinix.middleware.config.MiddlewareProperties;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Builds EpiCenter downloads using configurable BD field positions, not the direct M50 profile. */
@Component
public class EpicenterOrderEncoder {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private final EpicenterFieldMap map;
    private final MiddlewareProperties properties;
    private final Clock clock;
    @Autowired
    public EpicenterOrderEncoder(EpicenterFieldMap map, MiddlewareProperties properties) {
        this(map, properties, Clock.systemUTC());
    }
    EpicenterOrderEncoder(EpicenterFieldMap map, MiddlewareProperties properties, Clock clock) {
        this.map = map; this.properties = properties; this.clock = clock;
    }
    public String encode(OrderRequest request) {
        StringBuilder text = new StringBuilder(header());
        RecordBuilder patient = new RecordBuilder("P", 1);
        if (request.patient() != null) {
            var p = request.patient();
            String combinedName = String.join(" ", java.util.stream.Stream.of(p.lastName(), p.firstName()).filter(Objects::nonNull).filter(s -> !s.isBlank()).toList());
            if (combinedName.length() > 40)
                throw new IllegalArgumentException("Combined patient name exceeds 40 characters including separator");
            patient.set("patient-id", p.patientId());
            patient.setComponents("patient-name", List.of(blank(p.lastName()), blank(p.firstName())));
            patient.set("patient-birth-date", p.birthDate() == null ? "" : formatDate(p.birthDate()));
            patient.set("patient-sex", p.sexCode());
        }
        text.append(patient.build()).append('\r');
        int sequence = 1;
        for (var test : request.tests()) {
            RecordBuilder order = new RecordBuilder("O", sequence++);
            order.set("accession", request.accession());
            order.set("isolate", request.isolate() == null ? "" : request.isolate().toString());
            order.set("organism", request.organismCode());
            order.set("test-code", test.testCode());
            order.set("order-sequence", test.consumableSequence());
            order.set("priority", test.priority());
            order.set("collected-at", request.collectedAt() == null ? "" : formatTimestamp(request.collectedAt()));
            order.set("specimen-type", request.specimenType());
            order.set("body-site", request.bodySite());
            text.append(order.build()).append('\r');
        }
        text.append("L|1|").append(request.replyToQueryId() == null ? "N" : "F").append('\r');
        if (text.length() > properties.astm().maxMessageBytes()) throw new IllegalArgumentException("Order message exceeds configured maximum");
        return text.toString();
    }
    public String noDataReply() { return header() + "L|1|I\r"; }
    private String header() {
        String[] header = new String[14];
        Arrays.fill(header, "");
        header[0] = "H"; header[1] = "\\^&"; header[4] = scalar(properties.astm().senderName());
        header[12] = "V1.00";
        header[13] = LocalDateTime.ofInstant(clock.instant(), properties.sourceZone()).format(TIMESTAMP);
        return String.join("|", header) + '\r';
    }

    private static String formatDate(java.time.LocalDate date) {
        if (date.getYear() < 1 || date.getYear() > 9999) throw new IllegalArgumentException("ASTM date requires a four-digit year");
        return date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }
    private static String formatTimestamp(LocalDateTime time) { formatDate(time.toLocalDate()); return time.format(TIMESTAMP); }

    private static String blank(String value) { return value == null ? "" : value; }
    private static String scalar(String value) {
        String s = blank(value);
        if (s.chars().anyMatch(c -> c < 32 || c > 126 || "|\\^&".indexOf(c) >= 0))
            throw new IllegalArgumentException("Order values must be printable ASCII without ASTM delimiters");
        return s;
    }
    private class RecordBuilder {
        private final String type;
        private final int sequence;
        private final Map<Integer, Map<Integer, Map<Integer, String>>> fields = new TreeMap<>();
        RecordBuilder(String type, int sequence) { this.type = type; this.sequence = sequence; }
        void set(String name, String value) { put(map.address(name), scalar(value)); }
        void setComponents(String name, List<String> values) {
            var a = map.address(name);
            for (int i = 0; i < values.size(); i++)
                put(new EpicenterFieldMap.Address(a.record(), a.field(), a.repeat(), a.component() + i), scalar(values.get(i)));
        }
        void put(EpicenterFieldMap.Address a, String value) {
            if (!type.equals(a.record())) throw new IllegalArgumentException("Order field map record mismatch");
            var components = fields.computeIfAbsent(a.field(), ignored -> new TreeMap<>())
                    .computeIfAbsent(a.repeat(), ignored -> new TreeMap<>());
            if (components.putIfAbsent(a.component(), value) != null)
                throw new IllegalArgumentException("Overlapping order field mappings");
        }
        String build() {
            List<String> result = new ArrayList<>(List.of(type, Integer.toString(sequence)));
            int last = fields.keySet().stream().mapToInt(Integer::intValue).max().orElse(2);
            for (int f = 3; f <= last; f++) {
                Map<Integer, Map<Integer, String>> repeats = fields.getOrDefault(f, Map.of());
                List<String> repetitions = new ArrayList<>();
                int repeatMax = repeats.keySet().stream().mapToInt(Integer::intValue).max().orElse(1);
                for (int r = 1; r <= repeatMax; r++) {
                    Map<Integer, String> components = repeats.getOrDefault(r, Map.of());
                    int componentMax = components.keySet().stream().mapToInt(Integer::intValue).max().orElse(1);
                    List<String> parts = new ArrayList<>();
                    for (int c = 1; c <= componentMax; c++) parts.add(components.getOrDefault(c, ""));
                    repetitions.add(String.join("^", parts));
                }
                result.add(String.join("\\", repetitions));
            }
            return String.join("|", result);
        }
    }
}
