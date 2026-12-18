# ASTM result tables

Each EpiCenter upload remains in `inbox_message.raw_astm` and `inbox_message.parsed_json`. Flyway migration V3 adds relational rows for searching and joins; it does not replace the existing inbox, frame journal, HTTP queue, or payload logs.

| ASTM record | Table | Parent |
| --- | --- | --- |
| P (patient) | `astm_patient` | `inbox_message.id` via `message_id` |
| O (order/test) | `astm_order` | `astm_patient.id` via `patient_row_id` |
| R (result/observation) | `astm_result` | `astm_order.id` via `order_row_id` |
| C (comment) | `astm_comment` | Current patient and, when present, current order |
| Q (host query) | `astm_query` | `inbox_message.id`; a query can have no patient/order/result |

This corresponds to the requested PID → OBR → OBX relationship, but the rows are named for ASTM record types. Every row also has a generated UUID `id`, `message_id`, `record_ordinal` (position in H/P/O/R/C/Q/L stream), and its original `raw_record`. The same patient or accession can appear in different messages; **`message_id` plus record ordinal** identifies each occurrence, while the patient and order foreign keys preserve the hierarchy inside one message. The raw message, parsed JSON, and EpiCenter's source identifier values remain available for reconciliation.

Key patient columns include EpiCenter patient ID, name components, birth-date text, sex, address, phone, admitting physician, diagnosis, and room. Order columns include accession, isolate, organism, test and consumable codes, priority, collection and receipt details, specimen type/body site, ordering physician, and finalization time. Result columns include type, antimicrobial, concentration/unit, test status, result value, result-data components 1–8, interpretations, preliminary/final flag, source timestamps, instrument and protocol details, and five additional result pairs. MIC values are stored as **text** because they may contain qualifiers such as `<=4` or `>8`. Source dates/times also stay as text to avoid inventing a time zone. Unmapped/unknown ASTM fields remain in the original raw message and `parsed_json` records list.

When an ASTM frame completes a message, `QueueStore.append` saves the raw message and HTTP job before acknowledging the frame. `ResultProcessingWorker` then parses the raw message to JSON and writes all relational rows in the **same database transaction** that marks the inbox message `processing_state=READY` and `relational_state=READY`. A database failure rolls that transaction back, leaving the raw message available for retry. A logical parse failure keeps the raw message and marks both states `REVIEW`; it creates no partial patient/order/result hierarchy.

On startup after V3, previously parsed `READY` inbox messages have `relational_state=PENDING`. The worker projects them from retained raw ASTM without replaying their HTTP jobs. Manual HTTP job reprocessing removes the prior relational rows and rebuilds them with the current field map. Check `relational_state` and `relational_error` in `GET /api/v1/results/{eventId}`. Use `GET /api/v1/results/{eventId}/relations` to inspect the linked rows.

For a new HTTP delivery, the worker reads mapped patient/order/result/comment/query values from these relational tables. It uses `inbox_message.parsed_json` for the ASTM header and complete original record list, and `inbox_message.raw_astm` for the original message included in the envelope. The worker saves the exact generated HTTP JSON to `delivery_job.payload_json` before posting it. Retries reuse that saved body, including jobs whose body was prepared by an earlier application version; this keeps retries identical for CMS deduplication. A message must have both `processing_state=READY` and `relational_state=READY` to be claimed for HTTP delivery.

Example MySQL queries:

```sql
SELECT i.id AS message_id, i.received_at, i.processing_state, i.relational_state,
       p.id AS patient_row_id, p.patient_id, p.patient_name,
       o.id AS order_row_id, o.accession, o.test_code,
       r.id AS result_row_id, r.result_type, r.test_status_code,
       r.result_value, r.preliminary_final
FROM inbox_message i
JOIN astm_patient p ON p.message_id = i.id
JOIN astm_order o ON o.patient_row_id = p.id
JOIN astm_result r ON r.order_row_id = o.id
WHERE i.id = '<eventId>'
ORDER BY p.record_ordinal, o.record_ordinal, r.record_ordinal;
```

```sql
SELECT id, received_at, processing_state, relational_state, relational_error
FROM inbox_message
WHERE relational_state IN ('PENDING','REVIEW')
ORDER BY received_at;
```

The application must be restarted with the new JAR for Flyway to apply V3 and the projection worker to run. Plan that restart when the serial session is idle; restarting during an ASTM transfer can cause EpiCenter to repeat the message. The existing deduplication and frame journal handle retransmission, but the timing should still be coordinated with the lab.
