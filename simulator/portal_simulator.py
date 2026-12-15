"""Standalone CMS portal test adapter. Uses only Python's standard library."""

import argparse
import json
import os
import re
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlparse
from urllib.request import Request, urlopen
from mysql_store import MySqlStore, StorageError
from demo_astm import order_astm, dummy_result

ROOT = Path(__file__).resolve().parent
MAX_BODY = 1_048_576
ID = re.compile(r"[A-Za-z0-9._:-]{1,100}\Z")
ASCII = re.compile(r"[\x20-\x7e]*\Z")


class MappingError(ValueError):
    pass


def required(obj, key, context):
    value = obj.get(key) if isinstance(obj, dict) else None
    if not isinstance(value, str) or not value.strip():
        raise MappingError(f"{context}.{key} is required")
    return value.strip()


def portal_order(payload, catalog, allow_demo=False):
    if not isinstance(payload, dict):
        raise MappingError("Request body must be a JSON object")
    visit = payload.get("visitInfo")
    patient = payload.get("patientInfo")
    panels = payload.get("panelArray")
    if not isinstance(visit, dict) or not isinstance(patient, dict) or not isinstance(panels, list) or not panels:
        raise MappingError("visitInfo, patientInfo and nonempty panelArray are required")

    order_id = required(visit, "uuid", "visitInfo")
    accession = required(visit, "webSampleId", "visitInfo")
    patient_id = required(patient, "webPatientId", "patientInfo")
    if not ID.fullmatch(order_id) or len(accession) > 20 or len(patient_id) > 16:
        raise MappingError("orderId, accession or patientId exceeds the middleware contract")
    if patient.get("webSampleId") not in (None, "", accession):
        raise MappingError("Patient sample ID disagrees with visit accession")

    first = required(patient, "webFirstName", "patientInfo")
    middle = patient.get("webMiddleName") or ""
    last = required(patient, "webLastName", "patientInfo")
    first = " ".join(x for x in (first, middle.strip()) if x)
    if len(first) > 40 or len(last) > 40 or len(first) + len(last) + 1 > 40:
        raise MappingError("Patient name exceeds EpiCenter's 40-character combined limit")
    for name, value in (("first name", first), ("last name", last), ("accession", accession), ("patient ID", patient_id)):
        if not ASCII.fullmatch(value) or any(c in value for c in "|\\^&"):
            raise MappingError(f"{name} contains an unsupported ASTM character")
    birth = required(patient, "webAgeOrDateOfBirth", "patientInfo")
    if not re.fullmatch(r"\d{8}(\d{6})?", birth):
        raise MappingError("patientInfo.webAgeOrDateOfBirth must start with YYYYMMDD")
    try:
        birth_date = datetime.strptime(birth[:8], "%Y%m%d").date().isoformat()
    except ValueError as error:
        raise MappingError("Invalid birth date") from error
    sex = {"MALE": "M", "FEMALE": "F", "M": "M", "F": "F"}.get(str(patient.get("webSex", "")).upper())
    if sex is None:
        raise MappingError("Patient sex needs an approved EpiCenter code mapping")

    mapped = []
    collected = set()
    specimen_types = set()
    for index, panel in enumerate(panels):
        if not isinstance(panel, dict):
            raise MappingError(f"panelArray[{index}] must be an object")
        if panel.get("webSampleId") != accession:
            raise MappingError(f"panelArray[{index}].webSampleId disagrees with accession")
        cms_id = required(panel, "test_id", f"panelArray[{index}]")
        entry = catalog.get(cms_id)
        if entry and entry.get("testOnly") is True and not allow_demo:
            raise MappingError(f"CMS test_id {cms_id} is preview-only; no order was sent")
        if not entry or entry.get("instrument") != "BD_PHOENIX_M50" or (entry.get("verified") is not True and not (allow_demo and entry.get("testOnly") is True)):
            raise MappingError(f"No verified Phoenix M50 mapping for CMS test_id {cms_id}; no order was sent")
        code = required(entry, "testCode", f"catalog[{cms_id}]")
        specimen_type = required(entry, "specimenType", f"catalog[{cms_id}]")
        if len(code) > 20 or len(specimen_type) > 20 or not ASCII.fullmatch(code + specimen_type):
            raise MappingError(f"Invalid verified mapping for {cms_id}")
        if any(c in code + specimen_type for c in "|\\^&"):
            raise MappingError(f"Invalid ASTM delimiters in mapping for {cms_id}")
        specimen_types.add(specimen_type)
        raw_time = panel.get("phlebotomyCollectedAt")
        if raw_time:
            try:
                collected.add(datetime.strptime(raw_time, "%Y-%m-%d %H:%M:%S").isoformat())
            except ValueError as error:
                raise MappingError(f"Invalid collection time for {cms_id}") from error
        urgent = str(panel.get("webStat", "0")) == "1" or str(visit.get("webIsUrgentOrder", "0")) == "1"
        mapped.append({"testCode": code, "priority": "A" if urgent else "R"})
    if len(specimen_types) != 1 or len(collected) > 1:
        raise MappingError("Panels have conflicting specimen types or collection times; split the CMS order")
    order = {"orderId": order_id, "accession": accession,
             "patient": {"patientId": patient_id, "lastName": last, "firstName": first,
                         "birthDate": birth_date, "sexCode": sex},
             "specimenType": specimen_types.pop(), "tests": mapped}
    if collected:
        order["collectedAt"] = collected.pop()
    return order


def make_handler(gateway_url, api_key, catalog_path, store):
    class Handler(BaseHTTPRequestHandler):
        def reply(self, status, body):
            encoded = json.dumps(body, separators=(",", ":")).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

        def read_json(self):
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError as error:
                raise MappingError("Invalid Content-Length") from error
            if length < 1 or length > MAX_BODY:
                raise MappingError("JSON body must be between 1 byte and 1 MiB")
            try:
                return json.loads(self.rfile.read(length))
            except (UnicodeDecodeError, json.JSONDecodeError) as error:
                raise MappingError("Invalid JSON body") from error

        def do_POST(self):
            path = urlparse(self.path).path
            release = re.fullmatch(r"/api/v1/simulator/orders/([A-Za-z0-9._:-]{1,100})/release", path)
            if not release and path not in ("/api/v1/simulator/orders/preview", "/api/v1/simulator/orders/submit", "/api/v1/simulator/results"):
                return self.reply(404, {"error": "Unknown endpoint"})
            try:
                if release:
                    order_id = release.group(1)
                    demo = store.demo(order_id)
                    saved = store.order(order_id)
                    if not demo or not saved or not saved["mappedOrder"]:
                        return self.reply(404, {"error": "Simulated order not found"})
                    if demo["resultEventId"]:
                        result = store.result(demo["resultEventId"])
                        return self.reply(200, {"state": "RELEASED", "simulated": True, "result": result})
                    result = dummy_result(saved["mappedOrder"], demo["createdAt"])
                    if store.save_result(result) == "CONFLICT":
                        return self.reply(409, {"error": "Simulated result ID already has different content"})
                    store.release_demo(order_id, result["eventId"])
                    return self.reply(200, {"state": "RELEASED", "simulated": True, "result": result})
                body = self.read_json()
                if path.endswith("/results"):
                    event_id = required(body, "eventId", "result")
                    if not ID.fullmatch(event_id):
                        raise MappingError("Invalid result eventId")
                    outcome = store.save_result(body)
                    if outcome == "CONFLICT":
                        return self.reply(409, {"error": "eventId already contains a different result"})
                    return self.reply(200, {"eventId": event_id, "duplicate": outcome == "DUPLICATE", "stored": True})
                order_id = required(body.get("visitInfo"), "uuid", "visitInfo") if isinstance(body, dict) else None
                if order_id is None or not ID.fullmatch(order_id):
                    raise MappingError("Invalid visitInfo.uuid")
                if not store.save_order(order_id, body):
                    return self.reply(409, {"error": "orderId already contains a different CMS request"})
                config = json.loads(catalog_path.read_text(encoding="utf-8"))
                catalog = {entry["cmsTestId"]: entry for entry in config.get("panels", [])}
                demo_panels = [bool(catalog.get(panel.get("test_id"), {}).get("testOnly"))
                               for panel in body.get("panelArray", []) if isinstance(panel, dict)]
                if any(demo_panels) and not all(demo_panels):
                    raise MappingError("Cannot mix demo and verified panels in one order")
                demo_mode = bool(demo_panels) and all(demo_panels)
                try:
                    order = portal_order(body, catalog, allow_demo=path.endswith("/preview") or demo_mode)
                except MappingError as error:
                    store.save_order(order_id, body, state="REJECTED", error=str(error))
                    raise
                if path.endswith("/preview"):
                    store.save_order(order_id, body, order, "PREVIEWED")
                    return self.reply(200, {"order": order, "forwarded": False})
                if demo_mode:
                    existing = store.demo(order_id)
                    raw = existing["rawAstm"] if existing else order_astm(order)
                    if not existing:
                        if not store.save_demo(order_id, raw):
                            return self.reply(409, {"error": "Simulated ASTM differs from the stored order"})
                        store.save_order(order_id, body, order, "SIMULATED")
                    return self.reply(200, {"state": existing["state"] if existing else "SIMULATED", "simulated": True,
                                            "machineSent": False, "forwarded": False,
                                            "orderId": order_id, "rawAstm": raw,
                                            "releaseUrl": f"/api/v1/simulator/orders/{order_id}/release"})
                store.save_order(order_id, body, order, "FORWARDING")
                request = Request(gateway_url.rstrip("/") + "/api/v1/orders",
                                  data=json.dumps(order).encode(), headers={"Content-Type": "application/json", **({"X-API-Key": api_key} if api_key else {})}, method="POST")
                try:
                    with urlopen(request, timeout=15) as response:
                        gateway_body = json.load(response)
                        store.save_order(order_id, body, order, "SUBMITTED", gateway_status=response.status, gateway_response=gateway_body)
                        return self.reply(response.status, {"order": order, "gateway": gateway_body, "forwarded": True})
                except HTTPError as error:
                    gateway_body = error.read(4096).decode("utf-8", errors="replace")
                    store.save_order(order_id, body, order, "GATEWAY_ERROR", error="Gateway rejected order", gateway_status=error.code,
                                     gateway_response={"body": gateway_body})
                    return self.reply(error.code, {"error": "Gateway rejected order", "gatewayStatus": error.code,
                                                   "gatewayBody": gateway_body})
                except (URLError, TimeoutError):
                    store.save_order(order_id, body, order, "GATEWAY_ERROR", error="Gateway unavailable; delivery may be uncertain")
                    return self.reply(503, {"error": "Middleware gateway is unavailable; no order was forwarded"})
            except (ValueError, KeyError, TypeError) as error:
                self.reply(422, {"error": str(error)})
            except (StorageError, OSError):
                self.reply(503, {"error": "Simulator storage unavailable; request was not durably acknowledged"})

        def do_GET(self):
            path = urlparse(self.path).path
            if path == "/api/v1/simulator/health":
                try:
                    store.query("SELECT 1;")
                    return self.reply(200, {"application": "portal-simulator", "database": "UP", "gatewayUrl": gateway_url})
                except StorageError:
                    return self.reply(503, {"application": "portal-simulator", "database": "DOWN"})
            astm = re.fullmatch(r"/api/v1/simulator/orders/([A-Za-z0-9._:-]{1,100})/astm", path)
            if astm:
                try:
                    value = store.demo(astm.group(1))
                except StorageError:
                    return self.reply(503, {"error": "Simulator storage unavailable"})
                return self.reply(200, value) if value else self.reply(404, {"error": "Simulated ASTM not found"})
            for prefix, getter in (("/api/v1/simulator/results/", store.result),
                                   ("/api/v1/simulator/orders/", store.order)):
                if path.startswith(prefix):
                    try:
                        value = getter(path[len(prefix):])
                    except StorageError:
                        return self.reply(503, {"error": "Simulator storage unavailable"})
                    return self.reply(200, value) if value else self.reply(404, {"error": "Not found"})
            self.reply(404, {"error": "Unknown endpoint"})

    return Handler


def main():
    parser = argparse.ArgumentParser(description="Standalone CMS portal simulator")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8093)
    parser.add_argument("--gateway-url", default="http://127.0.0.1:8092")
    parser.add_argument("--catalog", type=Path, default=ROOT / "panel-codes.json")
    parser.add_argument("--init-only", action="store_true", help="Create simulator tables and exit")
    args = parser.parse_args()
    store = MySqlStore()
    store.initialize()
    if args.init_only:
        print(f"Simulator tables ready in MySQL database {store.database}")
        return
    server = ThreadingHTTPServer((args.host, args.port), make_handler(args.gateway_url,
                                 os.environ.get("MIDDLEWARE_API_KEY", ""), args.catalog, store))
    print(f"Portal simulator listening at http://{args.host}:{args.port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        server.server_close()


if __name__ == "__main__":
    main()
