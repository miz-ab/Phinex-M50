# Ten isolated portal orders

The ten synthetic Culture Body Fluid orders are in [test-portal-orders.json](../examples/test-portal-orders.json). They use the same `visitInfo` / `patientInfo` / `panelArray` shape as the supplied CMS example. The first accession is `BA3490QEVOI`, matching the sample EpiCenter query. The other accessions are `BA3490TST02` through `BA3490TST10`. Every patient name and ID is marked `TEST`.

These ten orders were inserted into the existing MySQL `epicenter_middleware` database through `POST /api/v1/portal-orders/test`. Each has one row in `portal_order` and one linked row in `portal_order_panel`; the entire source JSON is in `portal_order.raw_json`.

```sql
SELECT accession, status, test_order, transmission_enabled, order_processed
FROM portal_order ORDER BY accession;
SELECT COUNT(*) FROM portal_order_panel;
```

At seeding, all ten were `PENDING_MAPPING`, `test_order=1`, `transmission_enabled=0`, and `order_processed=0`. No portal serial job was created. The CMS `test_id` is `246abc27-53ad-4b6a-9686-a977d404dd2d`; the EpiCenter LIS test and specimen codes are still unverified. Adding those codes later will make the orders `READY`, but **will not** release these test orders to the serial queue. Each test order requires a separate explicit enable step.

To regenerate the JSON or seed the same orders again without duplicates:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\seed-test-portal-orders.ps1 -GenerateOnly
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\seed-test-portal-orders.ps1
```

The second command requires the middleware API running at `http://127.0.0.1:8092`; use `-BaseUrl` if it runs elsewhere and `-ApiKey` if `MIDDLEWARE_API_KEY` is configured. Run with `SERIAL_ENABLED=false` while preparing test data.

## Query and transmission

When EpiCenter sends `Q|1|^BA3490QEVOI`, the normal receive path saves the raw message to `inbox_message`, parses the accession into `astm_query`, and logs a `PORTAL_QUERY_RECEIVED` event. The local lookup finds the test order but reports `TEST_ISOLATED`; it does not construct a serial response. A real portal order with a verified mapping is answered automatically using the existing `H/P/O/L|1|F` encoder and serial queue.

After the verified LIS test code and specimen code are recorded and you decide to transmit one test order, enable **that one** with its exact accession:

```http
PUT http://127.0.0.1:8092/api/v1/portal-orders/00000000-0000-4000-8000-000000000101/test-transmission
Content-Type: application/json

{"enabled":true,"confirmAccession":"BA3490QEVOI"}
```

The endpoint refuses to enable an order while mappings are missing. Setting `enabled` to `false` disables future automatic replies for that test order. It does not cancel an ASTM response already queued; inspect `/api/v1/jobs?channel=SERIAL` before changing an active test.

## Dedicated workflow log

All message audit events are also written to `logs/workflow.jsonl`, separate from `logs/application.log` and the existing `logs/messages.jsonl`. It includes the accepted portal JSON, query lookup state, constructed ASTM, serial send attempts and acknowledgments, received results, transformed JSON, and outgoing CMS HTTP attempts/responses. JSON lines are correlated by `messageId`; portal replies use outbound ID `PORTAL-{queryMessageId}`. The file rolls by date and size using the existing audit retention settings. It contains full message bodies, so restrict access to the lab integration team.

```powershell
Get-Content .\logs\workflow.jsonl -Tail 20
Select-String -Path .\logs\workflow.jsonl -Pattern 'BA3490QEVOI'
```

At seeding, the production workflow log contained ten `PORTAL_ORDER_STORED` entries. The temporary middleware process used to seed MySQL was stopped afterward, with serial and downstream HTTP delivery disabled throughout.
