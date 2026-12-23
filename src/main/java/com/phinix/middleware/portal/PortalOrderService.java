package com.phinix.middleware.portal;

import com.phinix.middleware.orders.OrderRequest;
import com.phinix.middleware.orders.OrderService;
import com.phinix.middleware.audit.MessageAuditEvent;
import com.phinix.middleware.audit.MessageAuditEvent.Stage;
import com.phinix.middleware.shared.ApiFailure;
import com.phinix.middleware.shared.Hashing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Portal orders are retained independently of the per-query ASTM transmissions. */
@Service
public class PortalOrderService {
    public record Receipt(String id, String accession, String status, boolean orderProcessed,
                          boolean testOrder, boolean transmissionEnabled,
                          List<String> missingMappings, String reviewReason, boolean duplicate) {}
    public record Mapping(String cmsTestId, String lisTestCode, String specimenType, String bodySite) {}
    public record QueryLookup(String accession, String portalOrderId, String status, boolean eligible) {}
    private record Panel(String testId, String name, String shortName, String sampleId,
                         String sampleTube, String priority, LocalDateTime collectedAt) {}
    private static final Logger log = LoggerFactory.getLogger(PortalOrderService.class);
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final OrderService orders;
    private final ApplicationEventPublisher events;

    public PortalOrderService(JdbcTemplate jdbc, JsonMapper json, OrderService orders,
                              ApplicationEventPublisher events) {
        this.jdbc = jdbc; this.json = json; this.orders = orders; this.events = events;
    }

    @Transactional
    public Receipt accept(Map<String, Object> payload) {
        return acceptInternal(payload, false);
    }

    @Transactional
    public Receipt acceptTest(Map<String, Object> payload) {
        return acceptInternal(payload, true);
    }

    private Receipt acceptInternal(Map<String, Object> payload, boolean testOrder) {
        Map<String, Object> visit = object(payload, "visitInfo");
        Map<String, Object> patient = object(payload, "patientInfo");
        String id = required(visit, "uuid", 36);
        try { UUID.fromString(id); }
        catch (IllegalArgumentException invalid) { bad("visitInfo.uuid must be a UUID"); }
        String accession = ascii(required(visit, "webSampleId", 20), "webSampleId");
        if (flag(visit.get("deleted")))
            bad("Deleted portal orders cannot be downloaded");
        String patientId = ascii(required(patient, "webPatientId", 16), "webPatientId");
        String sample = optional(patient, "webSampleId", 20);
        if (sample != null && !accession.equals(sample)) bad("patientInfo.webSampleId must match visitInfo.webSampleId");
        String firstName = optional(patient, "webFirstName", 40);
        String middleName = optional(patient, "webMiddleName", 40);
        String lastName = optional(patient, "webLastName", 40);
        LocalDate birth = birthDate(optional(patient, "webAgeOrDateOfBirth", 14));
        String sex = optional(patient, "webSex", 20);
        if (firstName != null) ascii(firstName, "webFirstName");
        if (middleName != null) ascii(middleName, "webMiddleName");
        if (lastName != null) ascii(lastName, "webLastName");
        String displayName = String.join(" ", java.util.stream.Stream.of(
                lastName == null ? middleName : lastName, firstName).filter(Objects::nonNull).toList());
        if (displayName.length() > 40) bad("Combined ASTM patient name exceeds 40 characters");
        List<Map<String,Object>> sourcePanels = array(payload, "panelArray");
        if (sourcePanels.isEmpty() || sourcePanels.size() > 100) bad("panelArray must contain 1 to 100 panels");
        List<Panel> panels = new ArrayList<>();
        for (var source : sourcePanels) {
            if (flag(source.get("deleted")))
                bad("Deleted portal panels cannot be downloaded");
            if (flag(source.get("test_declined")))
                bad("Declined portal panels cannot be downloaded");
            String testId = required(source, "test_id", 100);
            String panelSample = ascii(required(source, "webSampleId", 20), "panelArray.webSampleId");
            if (!accession.equals(panelSample)) bad("panelArray.webSampleId must match visitInfo.webSampleId");
            String visitId = optional(source, "visitUuid", 36);
            if (visitId != null && !id.equals(visitId)) bad("panelArray.visitUuid must match visitInfo.uuid");
            String panelPatient = optional(source, "orderPatientId", 16);
            if (panelPatient != null && !patientId.equals(panelPatient)) bad("panelArray.orderPatientId must match patientInfo.webPatientId");
            String priority = "1".equals(optional(source, "webStat", 5)) ? "A" : "R";
            panels.add(new Panel(testId, optional(source, "webPanelName", 255), optional(source, "webPanelShortName", 100),
                    panelSample, optional(source, "webSampleTube", 255), priority,
                    collectedAt(optional(source, "phlebotomyCollectedAt", 32))));
        }
        String raw = json.writeValueAsString(payload);
        String fingerprint = Hashing.sha256(raw);
        var existing = jdbc.query("SELECT fingerprint FROM portal_order WHERE id=?", (rs, n) -> rs.getString(1), id);
        if (!existing.isEmpty()) {
            if (!existing.getFirst().equals(fingerprint)) throw new ApiFailure(HttpStatus.CONFLICT, "Portal order ID already has different content");
            Receipt previous = receipt(id, true);
            if (previous.testOrder() != testOrder)
                throw new ApiFailure(HttpStatus.CONFLICT, "Portal order ID is already registered in a different mode");
            events.publishEvent(new MessageAuditEvent(Stage.PORTAL_ORDER_DUPLICATE, id,
                    Map.of("accession", accession, "testOrder", testOrder)));
            return previous;
        }
        if (!jdbc.query("SELECT id FROM portal_order WHERE accession=?", (rs, n) -> rs.getString(1), accession).isEmpty())
            throw new ApiFailure(HttpStatus.CONFLICT, "Accession already belongs to another portal order");
        String status = missing(panels).isEmpty() ? "READY" : "PENDING_MAPPING";
        LocalDateTime now = now();
        jdbc.update("INSERT INTO portal_order(id,accession,fingerprint,raw_json,patient_id,first_name,middle_name,last_name,birth_date,sex_code,status,order_processed,test_order,transmission_enabled,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,FALSE,?,FALSE,?,?)",
                id, accession, fingerprint, raw, patientId, firstName, middleName, lastName,
                birth == null ? null : Date.valueOf(birth), sex, status, testOrder, now, now);
        for (int i = 0; i < panels.size(); i++) {
            Panel p = panels.get(i);
            jdbc.update("INSERT INTO portal_order_panel(id,portal_order_id,ordinal,cms_test_id,panel_name,panel_short_name,sample_id,sample_tube,priority_code,collected_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), id, i + 1, p.testId(), p.name(), p.shortName(), p.sampleId(),
                    p.sampleTube(), p.priority(), p.collectedAt());
        }
        events.publishEvent(new MessageAuditEvent(Stage.PORTAL_ORDER_STORED, id,
                Map.of("accession", accession, "testOrder", testOrder,
                        "transmissionEnabled", false, "status", status, "rawJson", raw)));
        return receipt(id, false);
    }

    public QueryLookup lookup(String accession) {
        var rows = jdbc.query("SELECT id,status,test_order,transmission_enabled FROM portal_order WHERE accession=?",
                (rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)}, accession);
        if (rows.isEmpty()) return new QueryLookup(accession, "", "NOT_FOUND", false);
        var row = rows.getFirst();
        String status = (String) row[1];
        boolean eligible = ("READY".equals(status) || "ACKNOWLEDGED".equals(status))
                && (!(boolean) row[2] || (boolean) row[3]);
        return new QueryLookup(accession, (String) row[0],
                (boolean) row[2] && !(boolean) row[3] ? "TEST_ISOLATED" : status, eligible);
    }

    public Receipt receipt(String id, boolean duplicate) {
        var rows = jdbc.query("SELECT id,accession,status,order_processed,test_order,transmission_enabled,review_reason FROM portal_order WHERE id=?", (rs, n) ->
                new Receipt(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        rs.getBoolean(5), rs.getBoolean(6), List.of(), rs.getString(7), duplicate), id);
        if (rows.isEmpty()) throw new ApiFailure(HttpStatus.NOT_FOUND, "Portal order not found");
        var row = rows.getFirst();
        return new Receipt(row.id(), row.accession(), row.status(), row.orderProcessed(),
                row.testOrder(), row.transmissionEnabled(), missingForOrder(id), row.reviewReason(), duplicate);
    }

    @Transactional
    public Receipt setTestTransmission(String id, String confirmAccession, boolean enabled) {
        Receipt current = receipt(id, false);
        if (!current.testOrder()) throw new ApiFailure(HttpStatus.CONFLICT, "Only test orders use this control");
        if (!current.accession().equals(confirmAccession))
            throw new ApiFailure(HttpStatus.CONFLICT, "Confirmation accession does not match the test order");
        if (enabled && !Set.of("READY", "ACKNOWLEDGED").contains(current.status()))
            throw new ApiFailure(HttpStatus.CONFLICT, "Verified mappings are required before test transmission can be enabled");
        jdbc.update("UPDATE portal_order SET transmission_enabled=?,updated_at=? WHERE id=? AND test_order=TRUE",
                enabled, now(), id);
        events.publishEvent(new MessageAuditEvent(Stage.PORTAL_TEST_TRANSMISSION_CHANGED, id,
                Map.of("accession", current.accession(), "enabled", enabled)));
        return receipt(id, false);
    }

    @Transactional
    public Mapping configure(String cmsTestId, Mapping input) {
        if (!cmsTestId.equals(input.cmsTestId())) bad("Path and body CMS test IDs differ");
        String id = scalar(cmsTestId, 100, "cmsTestId");
        String code = ascii(scalar(input.lisTestCode(), 20, "lisTestCode"), "lisTestCode");
        String specimen = ascii(scalar(input.specimenType(), 20, "specimenType"), "specimenType");
        String body = input.bodySite() == null || input.bodySite().isBlank() ? null : ascii(scalar(input.bodySite(), 20, "bodySite"), "bodySite");
        Mapping desired = new Mapping(id, code, specimen, body);
        var previous = jdbc.query("SELECT lis_test_code,specimen_type,body_site FROM portal_test_mapping WHERE cms_test_id=?",
                (rs, n) -> new Mapping(id, rs.getString(1), rs.getString(2), rs.getString(3)), id);
        if (!previous.isEmpty()) {
            if (!desired.equals(previous.getFirst())) throw new ApiFailure(HttpStatus.CONFLICT, "Verified mapping differs; review queued orders before changing it");
            return desired;
        }
        jdbc.update("INSERT INTO portal_test_mapping(cms_test_id,lis_test_code,specimen_type,body_site,verified_at) VALUES (?,?,?,?,?)",
                id, code, specimen, body, now());
        events.publishEvent(new MessageAuditEvent(Stage.PORTAL_MAPPING_VERIFIED, id,
                Map.of("cmsTestId", id, "lisTestCode", code, "specimenType", specimen,
                        "bodySite", body == null ? "" : body)));
        jdbc.update("""
                UPDATE portal_order SET status='READY',updated_at=?
                WHERE status='PENDING_MAPPING' AND id IN (
                  SELECT portal_order_id FROM portal_order_panel WHERE cms_test_id=?
                ) AND NOT EXISTS (
                  SELECT 1 FROM portal_order_panel pp LEFT JOIN portal_test_mapping m ON m.cms_test_id=pp.cms_test_id
                  WHERE pp.portal_order_id=portal_order.id AND m.cms_test_id IS NULL
                )
                """, now(), id);
        return desired;
    }

    @Scheduled(fixedDelayString = "${middleware.portal-query.poll-millis:500}")
    public void pollQueries() {
        try { respondOne(); }
        catch (RuntimeException failure) { log.error("Portal query response failed; query retained ({})", failure.getClass().getSimpleName()); }
    }

    @Transactional
    public boolean respondOne() {
        // Result requests/ranges are excluded. A plain host query requests one accession.
        var candidates = jdbc.query("""
                SELECT i.id,p.id FROM inbox_message i
                JOIN astm_query q ON q.message_id=i.id
                JOIN portal_order p ON p.accession=q.starting_accession
                WHERE i.kind='QUERY' AND i.processing_state='READY' AND i.response_order_id IS NULL
                  AND p.status IN ('READY','ACKNOWLEDGED')
                  AND (p.test_order=FALSE OR p.transmission_enabled=TRUE)
                  AND (q.ending_accession IS NULL OR q.ending_accession='')
                  AND (q.test_code IS NULL OR q.test_code='')
                  AND (q.starting_patient_id IS NULL OR q.starting_patient_id='')
                  AND (SELECT COUNT(*) FROM astm_query q2 WHERE q2.message_id=i.id)=1
                  AND i.received_at>=?
                ORDER BY i.received_at,i.id LIMIT 1
                """, (rs, n) -> new String[] {rs.getString(1), rs.getString(2)}, now().minusMinutes(1));
        if (candidates.isEmpty()) return false;
        String queryId = candidates.getFirst()[0], portalId = candidates.getFirst()[1];
        String response = jdbc.queryForObject("SELECT response_order_id FROM inbox_message WHERE id=? FOR UPDATE", String.class, queryId);
        if (response != null) return false;
        var portal = jdbc.queryForMap("SELECT * FROM portal_order WHERE id=? FOR UPDATE", portalId);
        if (!Set.of("READY", "ACKNOWLEDGED").contains(portal.get("status"))) return false;
        if (dbBoolean(portal.get("test_order")) && !dbBoolean(portal.get("transmission_enabled")))
            return false;
        var panels = jdbc.query("""
                SELECT pp.priority_code,pp.collected_at,m.lis_test_code,m.specimen_type,m.body_site
                FROM portal_order_panel pp JOIN portal_test_mapping m ON m.cms_test_id=pp.cms_test_id
                WHERE pp.portal_order_id=? ORDER BY pp.ordinal
                """, (rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, LocalDateTime.class),
                        rs.getString(3), rs.getString(4), rs.getString(5)}, portalId);
        int expected = jdbc.queryForObject("SELECT COUNT(*) FROM portal_order_panel WHERE portal_order_id=?", Integer.class, portalId);
        if (panels.isEmpty() || panels.size() != expected) return false;
        String specimen = (String) panels.getFirst()[3], body = (String) panels.getFirst()[4];
        for (Object[] panel : panels) if (!Objects.equals(specimen, panel[3]) || !Objects.equals(body, panel[4])) {
            jdbc.update("UPDATE portal_order SET status='REVIEW',review_reason=?,updated_at=? WHERE id=?",
                    "Panels for one accession have different specimen type or body site mappings", now(), portalId);
            return false;
        }
        List<OrderRequest.Test> tests = panels.stream().map(row -> new OrderRequest.Test((String) row[2], null, (String) row[0])).toList();
        LocalDate birth = portal.get("birth_date") == null ? null : ((Date) portal.get("birth_date")).toLocalDate();
        String lastName = (String) portal.get("last_name");
        // Portal example has no surname; retain its second name in the ASTM name field.
        if (lastName == null || lastName.isBlank()) lastName = (String) portal.get("middle_name");
        OrderRequest request = new OrderRequest("PORTAL-" + queryId, (String) portal.get("accession"), null, null,
                new OrderRequest.Patient((String) portal.get("patient_id"), lastName, (String) portal.get("first_name"),
                        birth, sexCode((String) portal.get("sex_code"))),
                (LocalDateTime) panels.getFirst()[1], specimen, body, tests, UUID.fromString(queryId));
        var accepted = orders.accept(request);
        jdbc.update("INSERT INTO portal_order_response(id,portal_order_id,query_message_id,outbound_order_id,status,created_at) VALUES (?,?,?,?,'QUEUED',?)",
                UUID.randomUUID().toString(), portalId, queryId, accepted.order().id(), now());
        jdbc.update("UPDATE portal_order SET status=CASE WHEN order_processed THEN 'ACKNOWLEDGED' ELSE 'QUEUED' END,updated_at=? WHERE id=?", now(), portalId);
        events.publishEvent(new MessageAuditEvent(Stage.PORTAL_QUERY_MATCHED, queryId,
                Map.of("portalOrderId", portalId, "accession", portal.get("accession"),
                        "outboundOrderId", accepted.order().id(), "rawAstm", accepted.order().rawAstm())));
        return true;
    }

    private List<String> missing(List<Panel> panels) {
        List<String> result = new ArrayList<>();
        for (Panel p : panels) if (jdbc.query("SELECT cms_test_id FROM portal_test_mapping WHERE cms_test_id=?", (rs, n) -> rs.getString(1), p.testId()).isEmpty()
                && !result.contains(p.testId())) result.add(p.testId());
        return result;
    }
    private List<String> missingForOrder(String id) {
        return jdbc.query("SELECT DISTINCT pp.cms_test_id FROM portal_order_panel pp LEFT JOIN portal_test_mapping m ON m.cms_test_id=pp.cms_test_id WHERE pp.portal_order_id=? AND m.cms_test_id IS NULL ORDER BY pp.cms_test_id", (rs, n) -> rs.getString(1), id);
    }
    private static Map<String,Object> object(Map<String,Object> source, String key) {
        if (!(source.get(key) instanceof Map<?,?>)) bad(key + " must be an object");
        @SuppressWarnings("unchecked") Map<String,Object> result = (Map<String,Object>) source.get(key);
        return result;
    }
    private static List<Map<String,Object>> array(Map<String,Object> source, String key) {
        if (!(source.get(key) instanceof List<?>)) bad(key + " must be an array");
        List<Map<String,Object>> result = new ArrayList<>();
        for (Object item : (List<?>) source.get(key)) {
            if (!(item instanceof Map<?,?>)) bad("Each " + key + " item must be an object");
            @SuppressWarnings("unchecked") Map<String,Object> row = (Map<String,Object>) item;
            result.add(row);
        }
        return result;
    }
    private static String required(Map<String,Object> source, String key, int max) {
        String value = optional(source, key, max);
        if (value == null) bad(key + " is required");
        return value;
    }
    private static String optional(Map<String,Object> source, String key, int max) {
        Object value = source.get(key);
        if (value == null) return null;
        if (!(value instanceof String s)) { bad(key + " must be a string"); return null; }
        return s.isBlank() ? null : scalar(s, max, key);
    }
    private static String scalar(String value, int max, String key) {
        if (value == null || value.isBlank() || value.length() > max || value.chars().anyMatch(c -> c < 32)) bad(key + " is invalid or too long");
        return value;
    }
    private static String ascii(String value, String key) {
        if (value.chars().anyMatch(c -> c > 126 || "|\\^&".indexOf(c) >= 0)) bad(key + " must be printable ASCII without ASTM delimiters");
        return value;
    }
    private static LocalDate birthDate(String raw) {
        if (raw == null) return null;
        try { return LocalDate.parse(raw.substring(0,8), DateTimeFormatter.BASIC_ISO_DATE); }
        catch (RuntimeException invalid) { bad("webAgeOrDateOfBirth must start with yyyyMMdd"); return null; }
    }
    private static LocalDateTime collectedAt(String raw) {
        if (raw == null) return null;
        try { return LocalDateTime.parse(raw, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")); }
        catch (RuntimeException invalid) { bad("phlebotomyCollectedAt must be yyyy-MM-dd HH:mm:ss"); return null; }
    }
    private static String sexCode(String raw) {
        if (raw == null) return null;
        return switch (raw.toUpperCase(Locale.ROOT)) { case "MALE", "M" -> "M"; case "FEMALE", "F" -> "F"; default -> null; };
    }
    private static boolean flag(Object value) {
        return value != null && !Boolean.FALSE.equals(value) && !Integer.valueOf(0).equals(value)
                && !"0".equals(value) && !"false".equalsIgnoreCase(String.valueOf(value))
                && !"".equals(value);
    }
    private static boolean dbBoolean(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return n.intValue() != 0;
        return "true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(String.valueOf(value));
    }
    private static LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC); }
    private static void bad(String reason) { throw new ApiFailure(HttpStatus.BAD_REQUEST, reason); }
}
