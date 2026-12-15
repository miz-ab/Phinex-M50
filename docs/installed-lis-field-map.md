# Installed EpiCenter LIS field map (14 December 2026)

Source: the EpiCenter **LIS Field Map** screenshots supplied by the operator. Addresses below are `record,field,repeat,component`, all one-based. These are addresses in EpiCenter's current configuration, not instructions from the screenshot. `GET /api/v1/field-map` shows the running middleware's configured values.

| EpiCenter label | Address | Middleware use |
| --- | --- | --- |
| Patient ID | P,4,1,1 | Order generation and result parsing |
| Patient Last Name | P,6,1,1 | Order generation and result parsing |
| Patient First Name | P,6,1,2 | Order generation and result parsing |
| Date of Birth | P,8,1,1 | Order generation and result parsing |
| Patient Sex Code | P,9,1,1 | Order generation and result parsing |
| Accession Number | O,3,1,1 | Order generation and result parsing |
| Isolate Number | O,3,1,2 | Order generation and result parsing |
| Organism LIS Code | O,3,1,3 | Order generation and result parsing |
| Test Code | O,5,1,4 | Order generation and result parsing |
| Test Sequence Number | O,5,1,5 | Order generation and result parsing |
| Priority | O,6,1,1 | Order generation |
| Collection Date/Time | O,8,1,1 | Order generation |
| Specimen Type Code | O,16,1,1 | Order generation |
| Body Site Code | O,16,1,2 | Order generation |
| Result Type / Antimicrobial Code | R,3,1,4 / R,3,1,6 | Result parsing |
| Test Status Code | R,4,1,1 | Result parsing |
| Result Data Fields 1–8 | R,4,1,2–9 | Result parsing; all components are retained |
| Preliminary/Final Status | R,9,1,1 | Result parsing |
| Start Date/Time | R,12,1,1 | Result parsing |
| Test Result / Complete Date/Time | R,13,1,1 / R,13,2,1 | Result parsing |
| Instrument Type / Number / Location | R,14,1,1 / R,14,1,4 / R,14,1,5 | Result parsing |
| Request Starting Accession Number | Q,3,1,2 | Query parsing and matching |
| Request Starting Patient ID / Sequence Number | Q,3,1,1 / Q,3,1,3 | Configured; raw query fields retained |
| Request Ending Patient ID / Accession / Sequence | Q,4,1,1–3 | Configured; raw query fields retained |
| Request Test Code / Test Status Code | Q,5,1,1–2 | Configured; raw query fields retained |
| Request Instrument Type / Number / Result Qualifier | Q,5,1,3–5 | Configured; raw query fields retained |
| Request Time Qualifier / Starting / Ending Date-Time | Q,6,1,1 / Q,7,1,1 / Q,8,1,1 | Configured; raw query fields retained |
| Request Information Status Code | Q,13,1,1 | Configured; raw query fields retained |

The photos also show other enabled fields such as room number, comments, specimen action, physician details, patient address, and isolate source tests. ASTM records retain every original field in `records`, and the complete raw ASTM is stored separately. Those fields do not all have dedicated CMS JSON properties yet. Add them to the typed model only after deciding which CMS fields need them.

For `R,4`, the meaning of data fields depends on the result type. For example, data field 1 can be MIC for AST or organism code for ID. Susceptibility and resistance-marker interpretation therefore depends on the actual result type and codes. Compare an authorized test result against the EpiCenter report before using the mapped JSON clinically.

The supplied **System Log** screenshot shows repeated messages about a network interface/instrument NIC address and missing Phoenix panel lot definitions. It does not show an ASTM ENQ/ACK exchange or prove the LIS serial link is working. Diagnose serial activity through `GET /api/v1/health` and the middleware logs during a known EpiCenter upload.
