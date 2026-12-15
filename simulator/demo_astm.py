"""Logical ASTM examples for the simulator; no serial framing or clinical results."""

import uuid
from datetime import datetime, timezone


def record(kind, sequence, values):
    fields = [kind, str(sequence)]
    for field, components in values.items():
        while len(fields) < field:
            fields.append("")
        fields[field - 1] = "^".join(components)
    return "|".join(fields) + "\r"


def header(timestamp=None):
    fields = ["H", "\\^&"] + [""] * 12
    fields[4] = "SIMULATOR-ONLY"
    fields[12] = "V1.00"
    fields[13] = (datetime.fromisoformat(timestamp.replace("Z", "+00:00")) if timestamp
                  else datetime.now(timezone.utc)).strftime("%Y%m%d%H%M%S")
    return "|".join(fields) + "\r"


def patient(order):
    person = order["patient"]
    return record("P", 1, {4: [person["patientId"]],
                           6: [person["lastName"], person["firstName"]],
                           8: [person["birthDate"].replace("-", "")],
                           9: [person["sexCode"]]})


def order_record(order, sequence, test):
    fields = {3: [order["accession"]], 5: ["", "", "", test["testCode"]],
              6: [test["priority"]], 16: [order["specimenType"]]}
    if order.get("collectedAt"):
        fields[8] = [order["collectedAt"].replace("-", "").replace(":", "").replace("T", "")]
    return record("O", sequence, fields)


def order_astm(order):
    return header() + patient(order) + "".join(order_record(order, index, test)
        for index, test in enumerate(order["tests"], 1)) + "L|1|N\r"


def dummy_result(order, received_at):
    event_id = str(uuid.uuid5(uuid.NAMESPACE_URL, "simulator-result:" + order["orderId"]))
    logical = header(received_at) + patient(order)
    result_orders = []
    for index, test in enumerate(order["tests"], 1):
        logical += order_record(order, index, test)
        logical += record("R", index, {3: ["", "", "", "SIM_DEMO"],
                                        4: ["SIMULATED", "NO_CLINICAL_RESULT"], 9: ["F"]})
        result_orders.append({"accession": order["accession"], "testCode": test["testCode"],
                              "results": [{"type": "SIM_DEMO", "statusCode": "SIMULATED",
                                           "value": "NO_CLINICAL_RESULT", "preliminaryFinal": "F"}]})
    logical += "L|1|N\r"
    return {"schemaVersion": 1, "eventId": event_id, "instrumentId": "SIMULATOR-ONLY",
            "kind": "RESULT", "receivedAt": received_at, "sourceTimezone": "UTC",
            "message": {"patients": [{"patientId": order["patient"]["patientId"],
                                      "name": order["patient"]["lastName"] + " " + order["patient"]["firstName"],
                                      "orders": result_orders}]},
            "rawAstm": logical, "simulated": True, "sourceOrderId": order["orderId"]}
