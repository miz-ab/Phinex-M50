"""Simulator-only MySQL persistence through the installed MySQL CLI.

All dynamic SQL values are UTF-8 hex literals; no user data enters shell commands.
"""

import hashlib
import json
import os
import re
import subprocess


class StorageError(RuntimeError):
    pass


def sql_text(value):
    if value is None:
        return "NULL"
    return "CONVERT(UNHEX('" + str(value).encode("utf-8").hex() + "') USING utf8mb4)"


class MySqlStore:
    def __init__(self, client=None, host=None, port=None, user=None, password=None, database=None):
        self.client = client or os.environ.get("MYSQL_CLIENT", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")
        self.host = host or os.environ.get("DATABASE_HOST", "127.0.0.1")
        self.port = int(port or os.environ.get("DATABASE_PORT", "3307"))
        self.user = user or os.environ.get("DATABASE_USER", "root")
        self.password = password if password is not None else os.environ.get("DATABASE_PASSWORD", "root")
        self.database = database or os.environ.get("DATABASE_NAME", "epicenter_middleware")
        if not re.fullmatch(r"[A-Za-z0-9_]+", self.database):
            raise StorageError("Invalid database name")

    def query(self, sql):
        args = [self.client, "--protocol=tcp", "--host=" + self.host, "--port=" + str(self.port),
                "--user=" + self.user, "--database=" + self.database, "--default-character-set=utf8mb4",
                "--ssl-mode=DISABLED", "--batch", "--raw", "--skip-column-names"]
        env = os.environ.copy()
        env["MYSQL_PWD"] = self.password
        try:
            result = subprocess.run(args, input=sql, text=True, encoding="utf-8", capture_output=True,
                                    timeout=20, env=env, check=False)
        except (OSError, subprocess.TimeoutExpired) as error:
            raise StorageError("MySQL client unavailable or timed out") from error
        if result.returncode:
            # Avoid returning SQL or patient payloads from database error text.
            raise StorageError("MySQL operation failed; check database availability and simulator table permissions")
        return [line.split("\t") for line in result.stdout.splitlines() if line]

    def initialize(self):
        self.query("""
            CREATE TABLE IF NOT EXISTS simulator_order_request (
              order_id VARCHAR(100) PRIMARY KEY, fingerprint CHAR(64) NOT NULL,
              cms_json LONGTEXT NOT NULL, mapped_json LONGTEXT,
              state VARCHAR(24) NOT NULL, gateway_status INT, gateway_response LONGTEXT,
              error_text VARCHAR(512), created_at DATETIME(6) NOT NULL,
              updated_at DATETIME(6) NOT NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
            CREATE TABLE IF NOT EXISTS simulator_result_event (
              event_id VARCHAR(100) PRIMARY KEY, sha256 CHAR(64) NOT NULL,
              body_json LONGTEXT NOT NULL, received_at DATETIME(6) NOT NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
            CREATE TABLE IF NOT EXISTS simulator_demo_exchange (
              order_id VARCHAR(100) PRIMARY KEY, order_astm LONGTEXT NOT NULL,
              state VARCHAR(24) NOT NULL, result_event_id VARCHAR(100),
              created_at DATETIME(6) NOT NULL, released_at DATETIME(6),
              CONSTRAINT simulator_demo_order_fk FOREIGN KEY (order_id)
                REFERENCES simulator_order_request(order_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
        """)

    def save_order(self, order_id, body, mapped=None, state="RECEIVED", error=None, gateway_status=None, gateway_response=None):
        raw = json.dumps(body, sort_keys=True, separators=(",", ":"))
        digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
        existing = self.query(f"""
            INSERT IGNORE INTO simulator_order_request
              (order_id,fingerprint,cms_json,mapped_json,state,created_at,updated_at)
              VALUES ({sql_text(order_id)},{sql_text(digest)},{sql_text(raw)},NULL,'RECEIVED',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6));
            SELECT fingerprint FROM simulator_order_request WHERE order_id={sql_text(order_id)};
        """)
        if not existing or existing[-1][0] != digest:
            return False
        mapped_json = json.dumps(mapped, sort_keys=True, separators=(",", ":")) if mapped is not None else None
        response_json = json.dumps(gateway_response, sort_keys=True, separators=(",", ":")) if gateway_response is not None else None
        # A later preview or failed retry must not downgrade an accepted submission.
        condition = "" if state in ("SUBMITTED", "SIMULATED", "RELEASED") else "AND state NOT IN ('SUBMITTED','SIMULATED','RELEASED')"
        self.query(f"""
            UPDATE simulator_order_request SET mapped_json={sql_text(mapped_json)},
              state={sql_text(state)}, error_text={sql_text(error)},
              gateway_status={gateway_status if gateway_status is not None else 'NULL'},
              gateway_response={sql_text(response_json)},updated_at=UTC_TIMESTAMP(6)
            WHERE order_id={sql_text(order_id)} AND fingerprint={sql_text(digest)} {condition};
        """)
        return True

    def order(self, order_id):
        rows = self.query(f"""SELECT HEX(cms_json),HEX(mapped_json),state,gateway_status,
            HEX(gateway_response),HEX(error_text),DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%s.%fZ'),
            DATE_FORMAT(updated_at,'%Y-%m-%dT%H:%i:%s.%fZ')
            FROM simulator_order_request WHERE order_id={sql_text(order_id)};""")
        if not rows:
            return None
        raw, mapped, state, status, response, error, created, updated = rows[0]
        decode = lambda value: bytes.fromhex(value).decode("utf-8") if value != "NULL" else None
        return {"orderId": order_id, "cmsRequest": json.loads(decode(raw)),
                "mappedOrder": json.loads(decode(mapped)) if mapped != "NULL" else None,
                "state": state, "gatewayStatus": int(status) if status != "NULL" else None,
                "gatewayResponse": json.loads(decode(response)) if response != "NULL" else None,
                "error": decode(error), "createdAt": created, "updatedAt": updated}

    def save_result(self, body):
        event_id = body["eventId"]
        raw = json.dumps(body, sort_keys=True, separators=(",", ":"))
        digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
        rows = self.query(f"""
            INSERT IGNORE INTO simulator_result_event(event_id,sha256,body_json,received_at)
              VALUES ({sql_text(event_id)},{sql_text(digest)},{sql_text(raw)},UTC_TIMESTAMP(6));
            SELECT ROW_COUNT(),sha256 FROM simulator_result_event WHERE event_id={sql_text(event_id)};
        """)
        if not rows or rows[-1][1] != digest:
            return "CONFLICT"
        return "STORED" if rows[-1][0] == "1" else "DUPLICATE"

    def result(self, event_id):
        rows = self.query(f"SELECT HEX(body_json) FROM simulator_result_event WHERE event_id={sql_text(event_id)};")
        return json.loads(bytes.fromhex(rows[0][0]).decode("utf-8")) if rows else None

    def save_demo(self, order_id, raw_astm):
        rows = self.query(f"""
            INSERT IGNORE INTO simulator_demo_exchange(order_id,order_astm,state,created_at)
              VALUES ({sql_text(order_id)},{sql_text(raw_astm)},'SIMULATED',UTC_TIMESTAMP(6));
            SELECT HEX(order_astm) FROM simulator_demo_exchange WHERE order_id={sql_text(order_id)};
        """)
        return bool(rows) and bytes.fromhex(rows[-1][0]).decode("utf-8") == raw_astm

    def demo(self, order_id):
        rows = self.query(f"""SELECT HEX(order_astm),state,result_event_id,
          DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%s.%fZ')
          FROM simulator_demo_exchange WHERE order_id={sql_text(order_id)};""")
        if not rows:
            return None
        raw, state, event_id, created = rows[0]
        return {"orderId": order_id, "rawAstm": bytes.fromhex(raw).decode("utf-8"),
                "state": state, "resultEventId": None if event_id == "NULL" else event_id,
                "createdAt": created}

    def release_demo(self, order_id, event_id):
        self.query(f"""START TRANSACTION;
          UPDATE simulator_demo_exchange SET state='RELEASED',result_event_id={sql_text(event_id)},
            released_at=UTC_TIMESTAMP(6) WHERE order_id={sql_text(order_id)};
          UPDATE simulator_order_request SET state='RELEASED',updated_at=UTC_TIMESTAMP(6)
            WHERE order_id={sql_text(order_id)};
          COMMIT;""")
