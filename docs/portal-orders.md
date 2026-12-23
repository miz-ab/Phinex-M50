# Portal order download when EpiCenter queries the LIS

The production middleware accepts the client portal JSON at `POST /api/v1/portal-orders` on the main application port (`8092` by default). This is separate from the simulator on `8093`. The middleware saves the entire request in `portal_order.raw_json` and extracts the patient and each `panelArray` entry into `portal_order` and `portal_order_panel`. The response is `202 Accepted` with a status and any CMS test IDs that still need a verified EpiCenter mapping. Repeating the same visit UUID and body returns `200` without a second order. A changed body for the same UUID or another order with the same accession returns `409`. Synthetic orders use `POST /api/v1/portal-orders/test`; these carry `test_order=1` and remain excluded from automatic serial replies until individually enabled.

```text
CMS JSON POST -> portal_order + portal_order_panel -> PENDING_MAPPING or READY
                                                        |
EpiCenter Q|1|^accession -> inbox_message + astm_query -> exact accession lookup
                                                        |
                                            verified mapping for every panel?
                                                        |
                                      H / P / O (one per panel) / L|1|F
                                                        |
                                 outbound_order + portal_order_response + SERIAL job
                                                        |
                                  COM port ASTM transfer and frame acknowledgment
                                                        |
                             order_processed=true; response=TRANSPORT_ACKNOWLEDGED
```

The lookup key is **`visitInfo.webSampleId`**, matched exactly to `Q` starting accession (field 3, component 2). `patientInfo.webSampleId` and every panel's `webSampleId` must match it. Your example order has `BA3480OMTUX`; a query for `BA3490QEVOI` will therefore receive no order. It must query `BA3480OMTUX` to match that order. The middleware does not create an automatic `L|1|I` no-data reply. Only a plain, single-accession host query received within the last minute is eligible for automatic response; old queries remain stored for inspection and EpiCenter must query again. When `QUERIES_URL` is blank, the query's HTTP job ends as `HANDLED_LOCALLY`; it is not posted to `RESULTS_URL`. Configure `QUERIES_URL` only if another system also needs query events.

## Verify the EpiCenter test code

EpiCenter's help states that unknown test codes are rejected and logged. The CMS `test_id`, panel name, panel number, and charge code are **not** automatically an EpiCenter LIS code. For the supplied `Culture Body Fluid` order, the CMS `test_id` is `246abc27-53ad-4b6a-9686-a977d404dd2d`. No LIS code or specimen code has been verified for it yet, so this order remains `PENDING_MAPPING` and cannot be downloaded.

After checking **EpiCenter Configuration > Available Tests** and the relevant coded specimen/body-site entries, add the confirmed mapping. Replace the example placeholders below with values shown in that installation:

```http
PUT http://127.0.0.1:8092/api/v1/portal-test-mappings/246abc27-53ad-4b6a-9686-a977d404dd2d
Content-Type: application/json

{
  "cmsTestId": "246abc27-53ad-4b6a-9686-a977d404dd2d",
  "lisTestCode": "<verified EpiCenter LIS code>",
  "specimenType": "<verified EpiCenter specimen code>",
  "bodySite": null
}
```

Use `X-API-Key` if configured. The mapping is immutable through this API once saved; a conflicting change returns `409` for review. All panels for an accession must have mappings before the order becomes `READY`. Multiple panels for one accession currently require the same specimen type and body site.

## Submit and inspect

Save the complete portal JSON in a local file and submit it. The request body is kept in MySQL even when the machine or network is unavailable.

```powershell
$body = Get-Content -Raw .\portal-order.json
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8092/api/v1/portal-orders' -ContentType 'application/json' -Body $body
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/portal-orders/15459c20-f794-11f1-ae4d-477e27f00c98'
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/jobs?channel=SERIAL&limit=20'
```

The reply maps `webPatientId` to ASTM P patient ID, first/last name to P name, date of birth and sex to P, accession to each O, each verified LIS test code to O test code, `webStat=1` to priority `A` (otherwise `R`), and the first panel's collection time and verified specimen/body-site codes to O. In the supplied example `webLastName` is null; the second name `ESEBWEN` is used in the ASTM last-name component so it is retained. Payment, agency and price fields remain in `raw_json`; they have no verified EpiCenter field mapping and are not transmitted.

The generated ASTM and its serial job can be read through `GET /api/v1/orders/{outboundOrderId}`. Automatic query replies use outbound ID `PORTAL-{queryMessageId}`. MySQL inspection:

```sql
SELECT id, accession, status, order_processed FROM portal_order ORDER BY created_at DESC;
SELECT portal_order_id, ordinal, cms_test_id, sample_id FROM portal_order_panel;
SELECT q.starting_accession, i.received_at, i.response_order_id
FROM astm_query q JOIN inbox_message i ON i.id=q.message_id ORDER BY i.received_at DESC;
SELECT portal_order_id, query_message_id, outbound_order_id, status, acknowledged_at
FROM portal_order_response ORDER BY created_at DESC;
```

`order_processed=true` and `TRANSPORT_ACKNOWLEDGED` mean EpiCenter acknowledged the serial frames and the middleware sent EOT. They do **not** prove that EpiCenter accepted the test into its clinical database. Check **LIS Status Display > Last message(s) received**, the query/download indicator, and **System Log Viewer** for rejected test or coded values. In a multi-user EpiCenter setup, the screenshot says LIS Status Display is available on the server workstation. Its Processing Query indicator is green while a query is awaiting information; Downloading turns green while the reply is received. The screenshots show COM1, 9600 baud, 8 data bits, no parity, 1 stop bit, ASTM 1381, packed frames, LIS communication enabled, and LIS Query enabled. Match those settings on the middleware's own serial adapter port; each PC labels its ports independently.

For results, the existing path remains: EpiCenter ASTM upload -> `inbox_message` -> parsed `astm_patient` / `astm_order` / `astm_result` -> HTTP delivery job -> configured `RESULTS_URL`.
The photographed EpiCenter setting **Auto Upload Isolate Results = Never** means isolate results will not upload automatically under that setting; use its configured release/upload workflow when validating the return path.
