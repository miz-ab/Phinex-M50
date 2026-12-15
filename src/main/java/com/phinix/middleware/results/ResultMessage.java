package com.phinix.middleware.results;

import com.phinix.middleware.astm.AstmRecord;
import java.util.List;

/** Raw fields accompany mapped values so unknown or disabled mappings never silently discard data. */
public record ResultMessage(String sender, String version, String messageTimestamp,
                            String terminationCode, List<Patient> patients,
                            List<Query> queries, List<AstmRecord> records) {
    public record Patient(String patientId, String name, String birthDate, String sex,
                          List<Order> orders, List<Comment> comments) {}
    public record Order(String accession, String isolate, String organism, String testCode,
                        String consumableSequence, boolean isolateLevel,
                        List<Observation> results, List<Comment> comments) {}
    public record Observation(String type, String consumableSequence, String antimicrobialCode,
                              String concentration, String concentrationUnit, String statusCode,
                              String value, String finalInterpretation, String interpretedInterpretation,
                              String expertInterpretation, String preliminaryFinal,
                              String startedAt, String resultAt, String completedAt,
                              String instrumentType, String instrumentNumber, String instrumentLocation,
                              List<List<String>> dataComponents, List<String> resistanceMarkers) {}
    public record Comment(String type, String text) {}
    public record Query(String accession, List<String> fields) {}
}
