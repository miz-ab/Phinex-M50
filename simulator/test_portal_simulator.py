import json
import hashlib
import os
import subprocess
import tempfile
import threading
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from portal_simulator import make_handler
from mysql_store import MySqlStore
from demo_astm import order_astm


class FakeStore:
    def __init__(self):
        self.orders = {}
        self.results = {}
        self.demos = {}

    def save_order(self, order_id, body, mapped=None, state="RECEIVED", error=None, gateway_status=None, gateway_response=None):
        fingerprint = hashlib.sha256(json.dumps(body, sort_keys=True, separators=(",", ":")).encode()).hexdigest()
        if order_id in self.orders and self.orders[order_id]["fingerprint"] != fingerprint:
            return False
        self.orders[order_id] = {"fingerprint": fingerprint, "cmsRequest": body, "mappedOrder": mapped,
                                 "state": state, "error": error, "gatewayStatus": gateway_status,
                                 "gatewayResponse": gateway_response}
        return True

    def order(self, order_id):
        return self.orders.get(order_id)

    def save_result(self, body):
        existing = self.results.get(body["eventId"])
        if existing is None:
            self.results[body["eventId"]] = body
            return "STORED"
        return "DUPLICATE" if existing == body else "CONFLICT"

    def result(self, event_id):
        return self.results.get(event_id)

    def query(self, sql):
        return [["1"]]

    def save_demo(self, order_id, raw_astm):
        if order_id in self.demos:
            return self.demos[order_id]["rawAstm"] == raw_astm
        self.demos[order_id] = {"orderId": order_id, "rawAstm": raw_astm,
                                "state": "SIMULATED", "resultEventId": None,
                                "createdAt": "2026-12-14T09:00:00.000000Z"}
        return True

    def demo(self, order_id):
        return self.demos.get(order_id)

    def release_demo(self, order_id, event_id):
        self.demos[order_id]["state"] = "RELEASED"
        self.demos[order_id]["resultEventId"] = event_id
        self.orders[order_id]["state"] = "RELEASED"


class Gateway(BaseHTTPRequestHandler):
    received = []

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.received.append(body)
        data = json.dumps({"order": {"id": body["orderId"]}, "job": {"status": "QUEUED"}}).encode()
        self.send_response(202)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


class PortalSimulatorTest(unittest.TestCase):
    def setUp(self):
        Gateway.received.clear()
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.store = FakeStore()
        self.catalog = root / "catalog.json"
        self.gateway = ThreadingHTTPServer(("127.0.0.1", 0), Gateway)
        self.gateway_thread = threading.Thread(target=self.gateway.serve_forever, daemon=True)
        self.gateway_thread.start()
        self.addCleanup(self.gateway.server_close)
        self.addCleanup(self.gateway.shutdown)
        self.simulator = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(
            f"http://127.0.0.1:{self.gateway.server_port}", "", self.catalog, self.store))
        self.simulator_thread = threading.Thread(target=self.simulator.serve_forever, daemon=True)
        self.simulator_thread.start()
        self.addCleanup(self.simulator.server_close)
        self.addCleanup(self.simulator.shutdown)

    def post(self, path, payload):
        request = Request(f"http://127.0.0.1:{self.simulator.server_port}{path}",
                          data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urlopen(request) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, json.load(error)

    def release(self, order_id):
        request = Request(f"http://127.0.0.1:{self.simulator.server_port}/api/v1/simulator/orders/{order_id}/release",
                          data=b"", method="POST")
        with urlopen(request) as response:
            return response.status, json.load(response)

    def test_unmapped_chemistry_sample_is_never_forwarded(self):
        self.catalog.write_text('{"panels": []}')
        path = Path(r"C:\Users\mizan\Downloads\Telegram Desktop\SampleOrder.json")
        sample = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {
            "visitInfo": {"uuid": "TEST", "webSampleId": "ACC"},
            "patientInfo": {"webPatientId": "PAT", "webFirstName": "FIRST", "webLastName": "LAST",
                            "webAgeOrDateOfBirth": "19900101", "webSex": "MALE", "webSampleId": "ACC"},
            "panelArray": [{"test_id": "CHEMISTRY", "webSampleId": "ACC"}]}
        status, response = self.post("/api/v1/simulator/orders/submit", sample)
        self.assertEqual(status, 422)
        self.assertIn("No verified Phoenix M50 mapping", response["error"])
        self.assertEqual(Gateway.received, [])

    def test_example_microbiology_panel_simulates_astm_and_release_without_gateway(self):
        self.catalog.write_text((Path(__file__).parent / "panel-codes.json").read_text(encoding="utf-8"))
        sample = json.loads((Path(__file__).parent / "sample-microbiology-preview.json").read_text(encoding="utf-8"))
        status, preview = self.post("/api/v1/simulator/orders/preview", sample)
        self.assertEqual(status, 200)
        self.assertFalse(preview["forwarded"])
        self.assertEqual(preview["order"]["tests"][0]["testCode"], "NMICID4")
        self.assertEqual(preview["order"]["specimenType"], "BLOOD")
        status, submitted = self.post("/api/v1/simulator/orders/submit", sample)
        self.assertEqual(status, 200)
        self.assertTrue(submitted["simulated"])
        self.assertFalse(submitted["machineSent"])
        self.assertIn("O|1|SIM-ACC-001", submitted["rawAstm"])
        self.assertIn("NMICID4", submitted["rawAstm"])
        self.assertEqual(self.store.demo("SIM-IDAST-PREVIEW-001")["rawAstm"], submitted["rawAstm"])
        status, released = self.release("SIM-IDAST-PREVIEW-001")
        self.assertEqual(status, 200)
        self.assertEqual(released["state"], "RELEASED")
        self.assertTrue(released["result"]["simulated"])
        self.assertEqual(released["result"]["message"]["patients"][0]["orders"][0]["results"][0]["value"], "NO_CLINICAL_RESULT")
        self.assertEqual(self.release("SIM-IDAST-PREVIEW-001")[1]["result"], released["result"])
        self.assertEqual(Gateway.received, [])

    def test_verified_order_preview_submit_and_result_callback(self):
        self.catalog.write_text(json.dumps({"panels": [{"cmsTestId": "TEST-PANEL", "instrument": "BD_PHOENIX_M50",
                                                        "testCode": "TEST-LIS-CODE", "specimenType": "BLOOD", "verified": True}]}))
        sample = json.loads((Path(__file__).parent / "sample-phoenix-order.json").read_text())
        sample["panelArray"][0]["test_id"] = "TEST-PANEL"
        status, preview = self.post("/api/v1/simulator/orders/preview", sample)
        self.assertEqual(status, 200)
        self.assertEqual(preview["order"]["tests"][0]["testCode"], "TEST-LIS-CODE")
        self.assertEqual(preview["order"]["patient"]["sexCode"], "M")
        self.assertFalse(preview["forwarded"])
        self.assertEqual(Gateway.received, [])
        status, submitted = self.post("/api/v1/simulator/orders/submit", sample)
        self.assertEqual(status, 202)
        self.assertTrue(submitted["forwarded"])
        self.assertEqual(Gateway.received, [preview["order"]])
        event = {"eventId": "event-1", "message": {"patients": []}}
        self.assertEqual(self.post("/api/v1/simulator/results", event)[1]["duplicate"], False)
        self.assertEqual(self.post("/api/v1/simulator/results", event)[1]["duplicate"], True)
        self.assertEqual(self.post("/api/v1/simulator/results", {"eventId": "event-1", "message": {"patients": [1]}})[0], 409)
        self.assertEqual(len(self.store.results), 1)
        self.assertEqual(self.store.order("SIM-PHOENIX-ORDER-001")["state"], "SUBMITTED")


class MySqlStoreTest(unittest.TestCase):
    def test_isolated_mysql_tables_and_persistence(self):
        schema = "epicenter_simtest_" + uuid.uuid4().hex
        store = MySqlStore(database=schema)
        admin = [store.client, "--protocol=tcp", "--host=" + store.host, "--port=" + str(store.port),
                 "--user=" + store.user, "--ssl-mode=DISABLED", "--batch", "--skip-column-names"]
        env = os.environ.copy()
        env["MYSQL_PWD"] = store.password
        def ddl(sql):
            return subprocess.run(admin, input=sql, text=True, capture_output=True, env=env, timeout=20)
        created = ddl("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;")
        if created.returncode:
            self.skipTest("Local MySQL server unavailable for isolated integration test")
        try:
            store.initialize()
            body = {"visitInfo": {"uuid": "SIM-1"}, "patientInfo": {"webFirstName": "TEST"}}
            self.assertTrue(store.save_order("SIM-1", body, state="REJECTED", error="No verified mapping"))
            self.assertEqual(store.order("SIM-1")["cmsRequest"], body)
            self.assertEqual(store.order("SIM-1")["state"], "REJECTED")
            self.assertFalse(store.save_order("SIM-1", {"changed": True}))
            event = {"eventId": "EVENT-1", "message": {"value": "µg/mL"}}
            self.assertEqual(store.save_result(event), "STORED")
            self.assertEqual(store.save_result(event), "DUPLICATE")
            self.assertEqual(store.save_result({"eventId": "EVENT-1", "message": {"value": "changed"}}), "CONFLICT")
            self.assertEqual(store.result("EVENT-1"), event)
            self.assertEqual(MySqlStore(database=schema).result("EVENT-1"), event)
            demo_order = {"orderId": "SIM-1", "accession": "ACC", "patient": {"patientId": "PAT", "lastName": "LAST",
                          "firstName": "FIRST", "birthDate": "1990-01-01", "sexCode": "M"},
                          "specimenType": "BLOOD", "tests": [{"testCode": "NMICID4", "priority": "R"}]}
            astm = order_astm(demo_order)
            self.assertTrue(store.save_demo("SIM-1", astm))
            self.assertEqual(store.demo("SIM-1")["rawAstm"], astm)
            store.release_demo("SIM-1", "EVENT-1")
            self.assertEqual(store.demo("SIM-1")["state"], "RELEASED")
            self.assertEqual(MySqlStore(database=schema).demo("SIM-1")["resultEventId"], "EVENT-1")
        finally:
            if schema.startswith("epicenter_simtest_"):
                ddl("DROP DATABASE " + schema + ";")


if __name__ == "__main__":
    unittest.main()
