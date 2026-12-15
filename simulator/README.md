# CMS portal simulator: complete API test guide

The simulator is a separate Python process on `127.0.0.1:8093`. It accepts the CMS JSON shape in `SampleOrder.json`, maps verified Phoenix M50 panels to the middleware order contract, and receives result JSON callbacks. It uses the **existing MySQL database** `localhost:3307/epicenter_middleware`. Its three tables, `simulator_order_request`, `simulator_demo_exchange`, and `simulator_result_event`, are separate from the middleware tables. The simulator never opens COM1.

The supplied CMS sample contains Fasting Blood Glucose and BUN/Creatinine chemistry panels. They are not Phoenix M50 microbiology tests. The default catalog contains only a **preview-only ID/AST example**, so the chemistry sample is stored as `REJECTED`, returns 422, and forwards nothing. A CMS test UUID, panel name, tube, or price cannot be treated as an EpiCenter LIS test code.

For a complete dummy run with no real patient or instrument transmission, use [sample-microbiology-preview.json](sample-microbiology-preview.json). It has synthetic IDs, a representative Phoenix ID/AST panel name, and `NMICID4` from the BD manual's example. Its `BLOOD` specimen value is illustrative; these codes have **not** been verified against this installation. The catalog marks the entry `testOnly:true`, so `/orders/submit` saves logical ASTM **inside the simulator** and never forwards it to the middleware or serial port. `/orders/{orderId}/release` then creates a clearly marked synthetic JSON result.

## CMS field mapping

| CMS JSON | Middleware JSON | EpiCenter ASTM |
| --- | --- | --- |
| `visitInfo.uuid` | `orderId`, stable retry key | Queue ID |
| `visitInfo.webSampleId` | `accession` | O,3,1,1 |
| `patientInfo.webPatientId` | `patient.patientId` | P,4,1,1 |
| `patientInfo.webLastName` | `patient.lastName` | P,6,1,1 |
| `patientInfo.webFirstName` plus optional `webMiddleName` | `patient.firstName` | P,6,1,2 |
| First 8 digits of `patientInfo.webAgeOrDateOfBirth` | `patient.birthDate` | P,8,1,1 |
| `patientInfo.webSex` | `patient.sexCode` (`M`/`F`) | P,9,1,1 |
| `panelArray[].test_id` | Verified catalog lookup → `tests[].testCode` | O,5,1,4 |
| Catalog `specimenType` | `specimenType` | O,16,1,1 |
| `panelArray[].phlebotomyCollectedAt` | `collectedAt` | O,8,1,1 |
| `panelArray[].webStat` / `visitInfo.webIsUrgentOrder` | `tests[].priority` (`A`/`R`) | O,6,1,1 |

Every panel must have a verified mapping and the same sample ID, specimen type, and collection time. The sample has no verified isolate, organism, or consumable sequence, so those remain blank. The simulator stores the full CMS request and mapped order in its MySQL table. The middleware stores its own generated ASTM and serial job. Results remain in the middleware's raw/parsed MySQL tables and are also stored as JSON callbacks in the simulator table.

## Start the simulator

Work from `C:\Users\mizan\Proje\Phinix`. The installed MySQL Workbench has Python 3.13; the `python` command currently resolves to a Windows app alias. The simulator uses the installed MySQL CLI, so no Python database package is needed.

```powershell
$python = 'C:\Users\mizan\AppData\Local\Programs\MySQLWorkbench\26.10.0\SourceDir\MySQL\MySQL Workbench\resources\app\shell\lib\Python3.13\python.exe'
& $python .\simulator\portal_simulator.py --init-only
& $python .\simulator\portal_simulator.py
```

The first command creates only the three simulator tables in `epicenter_middleware`; the second starts the API and blocks that terminal. Defaults: `DATABASE_HOST=127.0.0.1`, `DATABASE_PORT=3307`, `DATABASE_NAME=epicenter_middleware`, `DATABASE_USER=root`, `DATABASE_PASSWORD=root`. Override them through environment variables. `MYSQL_CLIENT` changes the MySQL CLI path. The password is passed to the CLI through a child-process environment variable, not a command argument. Optional flags are `--host`, `--port`, `--gateway-url`, and `--catalog`. If the gateway requires `X-API-Key`, set `MIDDLEWARE_API_KEY` in the simulator process. The tables contain patient data; keep the test API on loopback.

## Every simulator API request

Base URL: `http://127.0.0.1:8093/api/v1/simulator`.

| Method | Path | Body | Purpose |
| --- | --- | --- | --- |
| GET | `/health` | None | Check simulator and MySQL connection |
| POST | `/orders/preview` | Full CMS order JSON | Save CMS request and mapped order; do not call middleware |
| POST | `/orders/submit` | Full CMS order JSON | For `testOnly` panels, save logical ASTM in the simulator; for verified real panels, call middleware `POST /api/v1/orders` |
| GET | `/orders/{orderId}` | None | Read saved CMS JSON, mapping, state and gateway outcome |
| GET | `/orders/{orderId}/astm` | None | Read simulator-only saved ASTM and its state |
| POST | `/orders/{orderId}/release` | Empty | Generate and save a synthetic JSON result for a simulated order; idempotent |
| POST | `/results` | Middleware result envelope JSON | Save callback before returning 200; identical retry returns `duplicate:true`, changed same ID returns 409 |
| GET | `/results/{eventId}` | None | Read saved callback JSON |

Preview and submit reject an unmapped panel with 422 and store it as `REJECTED`. A changed CMS payload using an existing `visitInfo.uuid` returns 409. A demo submit returns `simulated:true`, `machineSent:false`, `forwarded:false`; a verified real submit may return HTTP 202 from the middleware, meaning the order was queued, not accepted by EpiCenter. Never mix demo and verified panels in one request.

### Request 1: health

```powershell
$base = 'http://127.0.0.1:8093/api/v1/simulator'
Invoke-RestMethod "$base/health"
```

Expect `database: UP`.

### Request 2: preview the supplied CMS order

```powershell
$cms = Get-Content -LiteralPath 'C:\Users\mizan\Downloads\Telegram Desktop\SampleOrder.json' -Raw
try {
  Invoke-RestMethod -Method Post -Uri "$base/orders/preview" -ContentType 'application/json' -Body $cms
} catch {
  $_.ErrorDetails.Message  # expected 422: no verified Phoenix mapping
}
```

For a complete **synthetic microbiology run**, restart the simulator after updating to this version, then send:

```powershell
$demo = Get-Content .\simulator\sample-microbiology-preview.json -Raw
Invoke-RestMethod -Method Post -Uri "$base/orders/preview" -ContentType 'application/json' -Body $demo
Invoke-RestMethod "$base/orders/SIM-IDAST-PREVIEW-001"
$submitted = Invoke-RestMethod -Method Post -Uri "$base/orders/submit" -ContentType 'application/json' -Body $demo
$submitted
Invoke-RestMethod "$base/orders/SIM-IDAST-PREVIEW-001/astm"
$released = Invoke-RestMethod -Method Post -Uri "$base/orders/SIM-IDAST-PREVIEW-001/release" -Body ''
$released.result | ConvertTo-Json -Depth 20
Invoke-RestMethod "$base/results/$($released.result.eventId)"
```

Expect HTTP 200 on preview and submit. The submit response contains `rawAstm`, `simulated:true`, and `machineSent:false`. The ASTM is saved in MySQL table `simulator_demo_exchange`. Release returns a JSON result with `simulated:true` and `NO_CLINICAL_RESULT`; it is also saved in `simulator_result_event`. Release does not upload anything to the middleware or CMS. Repeat release to see the same result. To test an actual EpiCenter submission, use a separately verified microbiology mapping as described below.

### Request 3: read that stored CMS request

```powershell
Invoke-RestMethod "$base/orders/7332f300-f771-11f1-a043-19b0c487e8bc"
```

This is the sample's `visitInfo.uuid`. Expect `state: REJECTED` and the original CMS JSON in `cmsRequest`.

### Prepare a verified Phoenix order

Obtain an approved Phoenix microbiology panel's **CMS `test_id`**, corresponding **EpiCenter LIS test code**, and **EpiCenter specimen-type code**. Create `simulator/panel-codes.local.json` with checked values:

```json
{
  "panels": [
    {
      "cmsTestId": "REPLACE-WITH-VERIFIED-CMS-TEST-ID",
      "instrument": "BD_PHOENIX_M50",
      "testCode": "REPLACE-WITH-VERIFIED-EPICENTER-LIS-CODE",
      "specimenType": "REPLACE-WITH-VERIFIED-EPICENTER-SPECIMEN-CODE",
      "verified": true
    }
  ]
}
```

Restart the simulator with `--catalog .\simulator\panel-codes.local.json`. Replace the test ID in `simulator/sample-phoenix-order.json` with the approved ID. Start the middleware with serial disabled for the first submit test:

```powershell
$env:SERIAL_ENABLED = 'false'
& 'C:\Users\mizan\.jdks\temurin-21.0.13.1\bin\java.exe' -jar .\target\epicenter-middleware-0.1.0.jar
```

### Request 4: preview the verified order

```powershell
$cms = Get-Content .\simulator\sample-phoenix-order.json -Raw
Invoke-RestMethod -Method Post -Uri "$base/orders/preview" -ContentType 'application/json' -Body $cms
```

Expect `forwarded:false` and the mapped middleware order JSON.

### Request 5: submit the verified order

```powershell
Invoke-RestMethod -Method Post -Uri "$base/orders/submit" -ContentType 'application/json' -Body $cms
Invoke-RestMethod "$base/orders/SIM-PHOENIX-ORDER-001"
```

Expect simulator state `SUBMITTED` and a middleware 202 for a new order, or 200 on an identical retry. While serial is disabled, the middleware serial job remains `QUEUED`. Use a new order ID and accession for each distinct test case.

### Middleware requests used for inspection

The simulator itself calls only `POST http://127.0.0.1:8092/api/v1/orders`, sending the mapped JSON and optional `X-API-Key`. You can make these additional read requests to the middleware:

```powershell
$gateway = 'http://127.0.0.1:8092/api/v1'
Invoke-RestMethod "$gateway/health"
$accepted = Invoke-RestMethod "$gateway/orders/SIM-PHOENIX-ORDER-001"
$jobId = $accepted.job.id
Invoke-RestMethod "$gateway/jobs/$jobId"
Invoke-RestMethod "$gateway/jobs/$jobId/attempts"
Invoke-RestMethod "$gateway/jobs/$jobId/payload"  # generated ASTM
```

Only after reviewing the queued order should you enable the middleware serial worker for a physical test. `TRANSPORT_ACKNOWLEDGED` means ASTM frames were acknowledged. Check EpiCenter's LIS log for logical order acceptance. Do not enable serial with unreviewed test orders waiting in the existing database.

### Requests 6 and 7: receive/read a result

For a real return-path test, set `RESULTS_URL=http://127.0.0.1:8093/api/v1/simulator/results` in the **middleware process** and restart it. After a specimen is processed and EpiCenter uploads a result, the middleware stores raw ASTM and parsed JSON in MySQL, then POSTs the result envelope to the simulator. Inspect both sides:

```powershell
$eventId = '<eventId from middleware HTTP job or simulator callback>'
Invoke-RestMethod "$base/results/$eventId"
Invoke-RestMethod "http://127.0.0.1:8092/api/v1/results/$eventId"
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/jobs?channel=HTTP&limit=50'
```

To test just the simulator callback, POST a clearly synthetic event. This does **not** create a middleware result:

```powershell
$fake = @{ eventId = 'SIM-CALLBACK-001'; message = @{ note = 'synthetic callback test' } } | ConvertTo-Json -Depth 5
Invoke-RestMethod -Method Post -Uri "$base/results" -ContentType 'application/json' -Body $fake
Invoke-RestMethod "$base/results/SIM-CALLBACK-001"
```

An order download does not make the instrument generate a result immediately. The specimen must be processed, and EpiCenter must upload the result according to the lab's release settings.

## Inspect the MySQL data

Use your MySQL client against port 3307, database `epicenter_middleware`:

```sql
SELECT order_id, state, gateway_status, created_at, updated_at
FROM simulator_order_request ORDER BY created_at DESC LIMIT 20;
SELECT order_id, state, result_event_id, created_at, released_at
FROM simulator_demo_exchange ORDER BY created_at DESC LIMIT 20;
SELECT event_id, received_at
FROM simulator_result_event ORDER BY received_at DESC LIMIT 20;
```

There is no automatic cleanup. The tables contain full patient messages; retain or remove individual simulator records according to your test-data policy.

## Automated tests

```powershell
$python = 'C:\Users\mizan\AppData\Local\Programs\MySQLWorkbench\26.10.0\SourceDir\MySQL\MySQL Workbench\resources\app\shell\lib\Python3.13\python.exe'
& $python -m unittest discover -s simulator -p 'test_*.py' -v
```

The tests use a mock gateway and a **unique temporary MySQL schema** that they create and remove. They never open COM1, send a real order, or modify the existing `epicenter_middleware` tables.
