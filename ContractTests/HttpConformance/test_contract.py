# Copyright (c) Cratis. All rights reserved.
# Licensed under the MIT license. See LICENSE file in the project root for full license information.

import base64
import copy
import json
import unittest
from unittest.mock import patch

import contract

ID = "11111111-1111-1111-1111-111111111111"
ID2 = "22222222-2222-2222-2222-222222222222"


class Response:
    def __init__(self, status, body):
        self.status = status
        self.headers = {"Content-Type": "application/json", "Cache-Control": "no-store"}
        self.content = json.dumps(body).encode()
    def read(self, limit):
        return self.content[:limit]
    def __enter__(self):
        return self
    def __exit__(self, *args):
        return False


def exchanges():
    def ok(**fields):
        return {"isSuccess": True, "isAuthorized": True, "isValid": True, "hasExceptions": False,
                "correlationId": ID, "validationResults": [], "exceptionMessages": [], **fields}
    row = {"id": ID, "title": "HTTP parity task", "completed": False}
    other = {"id": ID2, "title": "Distinct second task", "completed": False}
    done = dict(row, completed=True)
    return [(200, ok(data=[])), (200, ok(response={"id": ID, "title": row["title"]})),
            (200, ok(response={"id": ID2, "title": other["title"]})),
            (200, ok(data=row)), (200, ok(data=other)), (200, ok(data=other)), (200, ok(data=row)),
            (200, ok(data=[row, other])), (200, ok()), (200, ok(data=[row, other])),
            (200, ok(response=done)), (200, ok(data=[done, other])),
            (400, {"isSuccess": False, "isValid": False, "hasExceptions": False, "exceptionMessages": [],
                   "exceptionStackTrace": "", "validationResults": [{"reason": "malformedRequest"}]}),
            (200, ok(data=[done, other])), (404, {})]


def ok(**fields):
    return {"isSuccess": True, "isAuthorized": True, "isValid": True, "hasExceptions": False,
            "correlationId": ID, "validationResults": [], "exceptionMessages": [], **fields}


def failed(**fields):
    return dict(ok(), isSuccess=False, **fields)


class FakeHost:
    """Serves the scripted task-board replies, then behaves like a conformance host with a real ledger."""

    def __init__(self, host, replies=None, tamper=None):
        self.host = host
        self.replies = replies if replies is not None else exchanges()
        self.tamper = tamper
        self.ledger = {name: 0 for name in contract.COUNTERS}
        self.requests = []

    def role(self, request):
        header = request.get_header("X-ms-client-principal")
        if header is None:
            return None
        return json.loads(base64.b64decode(header))["userRoles"][0]

    def conformance(self, method, path, payload, role):
        malformed = [{"severity": 3, "message": contract.MALFORMED_MESSAGE, "members": [], "reason": "malformedRequest"}]
        required = [{"severity": 3, "message": "A name is required.", "members": ["name"], "reason": "rule", "state": None}]
        if path == "/api/conformance/ledger":
            return 200, ok(data=dict(self.ledger))
        if path.startswith("/api/conformance/register-conformance-item"):
            if payload["name"] == "":
                return 400, failed(isValid=False, validationResults=required)
            if path.endswith("/validate"):
                return 200, ok()
            self.ledger["register"] += 1
            return 200, ok()
        if path.endswith("/authenticated-conformance-command") or path.endswith("/admin-conformance-command"):
            counter = "authenticated" if "authenticated" in path else "admin"
            if role is None or (counter == "admin" and role != "conformance-admin"):
                return 403, failed(isAuthorized=False, authorizationFailureReason="denied")
            self.ledger[counter] += 1
            return 200, ok()
        if path.startswith("/api/conformance/echo"):
            if self.host != "dotnet":
                return 400, failed(isValid=False, validationResults=malformed)
            if method == "GET":
                self.ledger["echo"] += 1
                return 200, ok(data=[{"value": 0}])
            return 500, failed(hasExceptions=True, exceptionMessages=[contract.REDACTED_MESSAGE], exceptionStackTrace="")
        return 404, {}

    def __call__(self, request, timeout):
        index = len(self.requests)
        path = request.full_url[len("http://127.0.0.1:12345"):]
        payload = json.loads(request.data) if request.data and path.startswith("/api/conformance/") else None
        role = self.role(request)
        self.requests.append((request.method, path, request.data, role))
        if index < len(self.replies):
            status, body = self.replies[index]
        else:
            status, body = self.conformance(request.method, path, payload, role)
        if self.tamper:
            status, body = self.tamper(self, request.method, path, role, status, body)
        return Response(status, body)


class ContractTest(unittest.TestCase):
    def run_contract(self, replies=None, host="kotlin", tamper=None):
        recorded = []
        fired = []
        fake = FakeHost(host, replies, tamper)
        with patch.object(contract, "urlopen", side_effect=fake):
            result = contract.exercise("http://127.0.0.1:12345", recorded, host, fired)
        requests = [(method, "http://127.0.0.1:12345" + path, data) for method, path, data, _ in fake.requests]
        self.fired = fired
        self.fake = fake
        return result, recorded, requests

    def test_every_host_passes_all_cases_in_order_with_exact_divergences(self):
        for host in contract.HOSTS:
            with self.subTest(host=host):
                cases, evidence, _ = self.run_contract(host=host)
                self.assertEqual(list(contract.CASES), cases)
                self.assertEqual({key for key in contract.EXPECTED_DIVERGENCES if key[1] == host}, set(self.fired))
                for entry in evidence:
                    self.assertEqual(entry["json"], json.loads(entry["body"]))

    def test_unlisted_divergence_fails(self):
        def tamper(fake, method, path, role, status, body):
            if path.endswith("/validate") and "conformance" in path:
                body = dict(body, isValid=True)
            return status, body
        with self.assertRaisesRegex(AssertionError, "unlisted divergence"):
            self.run_contract(tamper=tamper)

    def test_stale_divergence_fails(self):
        def tamper(fake, method, path, role, status, body):
            if path.startswith("/api/conformance/echo") and method == "GET":
                fake.ledger["echo"] -= 1
                return 400, failed(isValid=False, validationResults=[
                    {"severity": 3, "message": contract.MALFORMED_MESSAGE, "members": [], "reason": "malformedRequest"}])
            return status, body
        with self.assertRaisesRegex(AssertionError, "stale divergence"):
            self.run_contract(host="dotnet", tamper=tamper)

    def test_changed_raw_body_fails(self):
        def tamper(fake, method, path, role, status, body):
            if path.endswith("/admin-conformance-command") and role == "conformance-user":
                return 200, ok()
            return status, body
        with self.assertRaisesRegex(AssertionError, "unlisted divergence"):
            self.run_contract(tamper=tamper)

    def test_projection_reads_the_raw_body_not_a_parsed_copy(self):
        exchange = {"status": 403, "body": json.dumps(ok()), "json": failed(isAuthorized=False)}
        self.assertEqual(True, contract.observe(exchange, ["isAuthorized"])["isAuthorized"])

    def test_ledger_delta_mutation_fails(self):
        def tamper(fake, method, path, role, status, body):
            if path.endswith("/admin-conformance-command") and role == "conformance-user":
                fake.ledger["admin"] += 1
            return status, body
        with self.assertRaisesRegex(AssertionError, "ledgerDelta"):
            self.run_contract(tamper=tamper)

    def test_divergence_declarations_are_validated(self):
        key = ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "status")
        reason = "Arc ConverterExtensions.cs:95 explains this value."
        self.assertIsNone(contract.validate_divergences({key: (200, reason)}))
        bad = [
            {key: (200, "")},
            {key: (200, "A long reason that cites no source line at all")},
            {("unknown-case",) + key[1:]: (200, reason)},
            {(key[0], "python") + key[2:]: (200, reason)},
            {key[:2] + ("unknown-exchange", "status"): (200, reason)},
            {key[:3] + ("unprojected",): (200, reason)},
            {key: (400, reason)},
        ]
        for divergences in bad:
            with self.subTest(divergences=divergences), self.assertRaises(ValueError):
                contract.validate_divergences(divergences)

    def test_principal_headers_are_sent_only_where_declared(self):
        self.run_contract()
        roles = {(method, path): role for method, path, _, role in self.fake.requests if "conformance-command" in path}
        self.assertEqual({("POST", "/api/conformance/authenticated-conformance-command"),
                          ("POST", "/api/conformance/admin-conformance-command")}, set(roles))
        sent = [(path.rsplit("/", 1)[1], role) for method, path, _, role in self.fake.requests
                if path.startswith("/api/conformance/") and not path.endswith("/ledger")]
        self.assertEqual([("validate", None), ("register-conformance-item", None), ("register-conformance-item", None),
                          ("authenticated-conformance-command", None),
                          ("authenticated-conformance-command", "conformance-user"),
                          ("admin-conformance-command", "conformance-user"),
                          ("admin-conformance-command", "conformance-admin"),
                          ("echo?value=not-a-number", None), ("echo", None)], sent)

    def test_shared_success_contract_is_exact_and_keeps_raw_bodies(self):
        cases, evidence, requests = self.run_contract(exchanges())
        self.assertEqual(14, len(cases))
        self.assertEqual(15 + 9 * 3, len(evidence))
        self.assertEqual(4, sum(method == "QUERY" for method, _, _ in requests))
        for entry in evidence:
            self.assertEqual(entry["json"], json.loads(entry["body"]))
        self.assertEqual({"taskId": ID}, json.loads(requests[10][2]))

    def test_boolean_flags_are_not_interchangeable_with_integers(self):
        replies = exchanges()
        replies[1][1]["isSuccess"] = 1
        with self.assertRaises(AssertionError):
            self.run_contract(replies)

    def test_status_field_type_state_and_execution_mutations_fail(self):
        mutations = [
            (1, "status", 201), (1, "response", {"id": ID, "title": "wrong"}),
            (3, "data", {"id": ID, "title": "HTTP parity task", "completed": True}),
            (4, "data", {"id": ID, "title": "HTTP parity task", "completed": False}),
            (5, "data", {"id": ID, "title": "HTTP parity task", "completed": False}),
            (6, "data", None), (7, "data", []), (9, "data", {"one": {}, "two": {}}),
            (9, "data", [{"id": ID, "title": "replaced", "completed": False}, {"id": ID2}]),
            (10, "response", {"id": ID, "title": "HTTP parity task", "completed": False}),
            (12, "status", 200), (13, "data", [{"id": ID}, {"id": ID2}]), (14, "status", 200),
        ]
        for index, field, value in mutations:
            replies = copy.deepcopy(exchanges())
            if field == "status":
                replies[index] = value, replies[index][1]
            else:
                replies[index][1][field] = value
            with self.subTest(index=index, field=field), self.assertRaises((AssertionError, TypeError)):
                self.run_contract(replies)

    def test_http_opener_ignores_proxies_and_refuses_redirects(self):
        from urllib.request import Request, ProxyHandler
        request = Request("http://127.0.0.1:12345/api/tasks")
        with patch.object(contract, "build_opener") as factory:
            contract.urlopen(request, 1)
        proxy, redirect = factory.call_args.args
        self.assertIsInstance(proxy, ProxyHandler)
        self.assertEqual({}, proxy.proxies)
        self.assertIsNone(redirect.redirect_request(request, None, 302, "Found", {}, "http://other-host/"))
        factory.return_value.open.assert_called_once_with(request, timeout=1)

    def test_non_loopback_origins_are_refused_before_network_access(self):
        for origin in ("https://127.0.0.1:1", "http://example.com:1", "http://127.0.0.1", "http://user@127.0.0.1:1",
                       "http://127.0.0.1:1/path", "http://127.0.0.1:1?query"):
            with self.subTest(origin=origin), patch.object(contract, "urlopen") as send:
                with self.assertRaises(ValueError):
                    contract.exercise(origin, [], "kotlin", [])
                send.assert_not_called()


if __name__ == "__main__":
    unittest.main()
