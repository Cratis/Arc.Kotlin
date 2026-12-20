# Copyright (c) Cratis. All rights reserved.
# Licensed under the MIT license. See LICENSE file in the project root for full license information.

import base64
import copy
import json
import re
import unittest
from collections import deque
from types import SimpleNamespace
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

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


def malformed_body():
    return 400, failed(isValid=False, validationResults=[
        {"severity": 3, "message": contract.MALFORMED_BODY_MESSAGE, "members": [], "reason": "malformedRequest"}])


class FakeStream:
    """A scripted server-sent event stream; an empty script models the per-read timeout."""

    def __init__(self, fake, status, headers):
        self.fake = fake
        self.status = status
        self.headers = headers
        self.lines = deque()
        self.closed = False
        self.pending_close = False
        self.eof = False

    def readline(self):
        if self.lines:
            return self.lines.popleft()
        if self.eof:
            return b""
        raise TimeoutError("timed out")

    def push(self, exchange, revision, correlation, split=False):
        body = ok(data=[{"id": "live", "revision": revision}], correlationId=correlation,
                  paging={"page": 0, "size": 0, "totalItems": 0 if self.fake.host == "dotnet" else 1,
                                    "totalPages": 0})
        if self.fake.tamper_frame:
            body = self.fake.tamper_frame(self.fake, exchange, body)
            if body is None:
                return
        text = json.dumps(body)
        if split:
            head, _, tail = text.partition(", ")
            self.lines.extend((b"data: " + head.encode() + b",\n", b"data:" + tail.encode() + b"\n", b"\n"))
        else:
            self.lines.extend((b"data: " + text.encode() + b"\n", b"\n"))

    def close(self):
        self.closed = True
        if self.fake.leak:
            return
        if self.fake.host == "dotnet":
            self.fake.live -= 1
        else:
            self.pending_close = True


class FakeHost:
    """Serves the scripted task-board replies, then behaves like a conformance host with a real ledger."""

    def __init__(self, host, replies=None, tamper=None, tamper_frame=None, stream=None, leak=False, extra_live=0,
                 split_frames=False):
        self.host = host
        self.tamper_frame = tamper_frame
        self.stream = stream or {}
        self.leak = leak
        self.extra_live = extra_live
        self.split_frames = split_frames
        self.live = 0
        self.streams = []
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
            return 200, ok(data=dict(self.ledger, live=self.live))
        if path == "/api/conformance/set-conformance-live":
            return self.set_live(payload["revision"])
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
            return 400, failed(hasExceptions=True, exceptionMessages=[contract.REDACTED_MESSAGE], exceptionStackTrace="")
        if method == "GET" and path == "/api/conformance/nullable":
            return 200, ok(data=[{"id": "full", "note": "present", "count": 2, "day": "2026-03-04"}, {"id": "sparse"}])
        if path.partition("?")[0] == "/api/conformance/ranked":
            return self.ranked(method, path, payload)
        if method == "POST":
            return self.echo_command(path, payload)
        return 404, {}

    def correlation(self, headers):
        return contract.ZERO_CORRELATION if self.host == "dotnet" else headers["X-Correlation-ID"]

    def open_stream(self, origin, path, headers, timeout):
        stream = FakeStream(self, self.stream.get("status", 200), self.stream.get("headers", {
            "Content-Type": "text/event-stream" + ("; charset=utf-8" if self.host == "dotnet" else ";charset=UTF-8"),
            "Cache-Control": "no-cache" if self.host == "dotnet" else "no-cache, no-store"}))
        stream.headers_sent = headers
        stream.eof = self.stream.get("eof", False)
        self.live += 1 + self.extra_live
        self.streams.append(stream)
        if self.host == "java":
            stream.lines.append(b": ping\n")
        stream.push("first-frame", 0, self.correlation(headers), self.split_frames)
        return stream

    def set_live(self, revision):
        for stream in self.streams:
            if stream.pending_close:
                stream.pending_close = False
                self.live -= 1
            elif not stream.closed:
                stream.push("second-frame", revision, self.correlation(stream.headers_sent), self.split_frames)
        return 200, ok()

    def ranked(self, method, path, payload):
        dotnet = self.host == "dotnet"
        if method == "GET":
            parameters = {key if dotnet else key.lower(): value[0]
                          for key, value in parse_qs(urlsplit(path).query).items()}
            page = int(parameters.get("page", 0))
            size = int(parameters.get("pageSize" if dotnet else "pagesize", 0))
            direction = parameters.get("sortDirection" if dotnet else "sortdirection")
            field = parameters.get("sortby") if not dotnet or direction else None
        else:
            paging, sorting = payload.get("paging", {}), payload.get("sorting", {})
            page, size = paging.get("page", 0), paging.get("pageSize", 0)
            field, direction = sorting.get("field"), sorting.get("direction")
        direction = direction.lower() if direction else None
        not_paged = {"page": 0, "size": 0, "totalItems": 0, "totalPages": 0}
        if page < 0 and dotnet:
            return 400, failed(isValid=False, paging=not_paged, validationResults=[{
                "message": "Page number must be greater than or equal to 0", "reason": "rule",
            }])
        if not dotnet and (page < 0 or size < 0 or direction not in (None, "asc", "ascending", "desc", "descending")):
            return 400, failed(isValid=False, paging=not_paged, validationResults=[{
                "message": contract.MALFORMED_MESSAGE, "reason": "malformedRequest",
            }])

        self.ledger["ranked"] += 1
        rows = [dict(id=id_, title=title, rank=rank) for id_, title, rank in (
            ("d", "Dogwood", 20), ("a", "Aspen", 30), ("e", "Elm", 40), ("b", "Birch", 10), ("c", "Cedar", 50),
        )]
        if field and field not in rows[0]:
            return 500, failed(hasExceptions=True, paging=not_paged, exceptionMessages=[contract.REDACTED_MESSAGE])
        if field:
            descending = direction == "desc" or (not dotnet and direction == "descending")
            rows.sort(key=lambda row: row[field], reverse=descending)
        paging = dict(not_paged, totalItems=len(rows)) if not dotnet or size else not_paged
        if size:
            paging.update(page=page, size=size, totalPages=-(-len(rows) // size))
            rows = rows[page * size:(page + 1) * size]
        return 200, ok(data=rows, paging=paging)

    def echo_command(self, path, payload):
        if path == "/api/conformance/record-conformance-note":
            if self.host == "kotlin" and "label" not in payload:
                return malformed_body()
            return self.echoed("note", payload)
        if path == "/api/conformance/apply-conformance-default":
            if self.host == "kotlin":
                payload = {"channel": "standard", **payload}
                if payload["channel"] is None:
                    return malformed_body()
            return self.echoed("defaulted", payload)
        if path == "/api/conformance/schedule-conformance-slot":
            return self.slot(payload)
        return 404, {}

    def echoed(self, counter, fields):
        self.ledger[counter] += 1
        return 200, ok(response={key: value for key, value in fields.items() if value is not None})

    def slot(self, payload):
        dotnet = self.host == "dotnet"
        at, day, length = payload["at"], payload["day"], payload.get("length")
        if day == "2026-02-30" or at == "not-a-time":
            return malformed_body()
        if dotnet:
            if length == "PT1H30M0.5S":
                return malformed_body()
            if at == "2026-03-04T05:06:07.123456789Z":
                at = "2026-03-04T05:06:07.1234567Z"
            if at.endswith("Z") or at == "2026-03-04T05:06:07":
                at = at.removesuffix("Z") + "+00:00"
            if length == "01:30:00.5":
                length = "01:30:00.5000000"
        else:
            if length == "01:30:00.5" or at == "2026-03-04T05:06:07":
                return malformed_body()
            if at == "2026-03-04T05:06:07.1234567+02:00":
                at = "2026-03-04T03:06:07.1234567Z"
        return self.echoed("slot", dict(payload, at=at, length=length))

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
    def run_contract(self, replies=None, host="kotlin", tamper=None, **options):
        recorded = []
        fired = []
        fake = FakeHost(host, replies, tamper, **options)
        with patch.object(contract, "urlopen", side_effect=fake), patch.object(contract, "open_stream", fake.open_stream):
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
                    if entry["body"]:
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
        sent = [(path.rsplit("/", 1)[1], role) for method, path, _, role in self.fake.requests if role is not None]
        self.assertEqual([("authenticated-conformance-command", "conformance-user"),
                          ("admin-conformance-command", "conformance-user"),
                          ("admin-conformance-command", "conformance-admin")], sent)

    def test_shared_success_contract_is_exact_and_keeps_raw_bodies(self):
        cases, evidence, requests = self.run_contract(exchanges())
        self.assertEqual(25, len(cases))
        self.assertEqual(15 + 34 * 3 + 8, len(evidence))
        self.assertEqual(7, sum(method == "QUERY" for method, _, _ in requests))
        for entry in evidence:
            if entry["body"]:
                self.assertEqual(entry["json"], json.loads(entry["body"]))
        self.assertEqual({"taskId": ID}, json.loads(requests[10][2]))

    def test_paged_row_mutations_fail(self):
        for field, value in (("id", None), ("title", "wrong"), ("rank", 0)):
            with self.subTest(field=field):
                def tamper(fake, method, path, role, status, body):
                    if path == "/api/conformance/ranked?page=0&pageSize=2&sortby=title&sortDirection=asc":
                        if field == "id":
                            body["data"].reverse()
                        else:
                            body["data"][0][field] = value
                    return status, body

                with self.assertRaisesRegex(AssertionError, rf"unlisted divergence .*'data\[\]\.{field}'"):
                    self.run_contract(tamper=tamper)

    def test_paging_metadata_mutations_fail(self):
        for field, value in (("totalItems", 0), ("totalPages", 4)):
            with self.subTest(field=field):
                def tamper(fake, method, path, role, status, body):
                    if path.startswith("/api/conformance/ranked?page=9&"):
                        body["paging"][field] = value
                    return status, body

                with self.assertRaisesRegex(AssertionError, rf"unlisted divergence .*'paging\.{field}'"):
                    self.run_contract(host="java", tamper=tamper)

    def test_rejected_query_execution_mutations_fail(self):
        for exchange, expected_status, delta in (("get-negative-page", 400, 1), ("query-unknown-sort-field", 500, -1)):
            with self.subTest(exchange=exchange):
                def tamper(fake, method, path, role, status, body):
                    if path.partition("?")[0] == "/api/conformance/ranked" and status == expected_status:
                        fake.ledger["ranked"] += delta
                    return status, body

                with self.assertRaisesRegex(AssertionError, rf"unlisted divergence .*'{exchange}', 'ledgerDelta'"):
                    self.run_contract(tamper=tamper)

    def test_dotnet_sorting_by_client_key_makes_divergence_stale(self):
        def tamper(fake, method, path, role, status, body):
            if path.startswith("/api/conformance/ranked?") and "sortBy=" in path:
                return FakeHost("kotlin").ranked(method, path, None)
            return status, body

        with self.assertRaisesRegex(AssertionError, "stale divergence .*'get-client-sort-key'"):
            self.run_contract(host="dotnet", tamper=tamper)

    def test_jvm_accepting_unknown_direction_is_an_unlisted_divergence(self):
        def tamper(fake, method, path, role, status, body):
            if path.startswith("/api/conformance/ranked?") and path.endswith("sortDirection=sideways"):
                return fake.ranked(method, path.removesuffix("sideways") + "asc", None)
            return status, body

        with self.assertRaisesRegex(AssertionError, "unlisted divergence .*'get-unknown-sort-direction', 'status'"):
            self.run_contract(tamper=tamper)

    def test_omitted_and_explicit_null_command_properties_are_sent_differently(self):
        self.run_contract()
        for route, member, omitted, explicit_null in (
            ("record-conformance-note", "note", "absent", "explicit-null"),
            ("apply-conformance-default", "channel", "omitted", "null"),
        ):
            with self.subTest(route=route):
                requests = [json.loads(data) for method, path, data, _ in self.fake.requests
                            if method == "POST" and path == f"/api/conformance/{route}"]
                self.assertIn({"label": omitted}, requests)
                self.assertIn({"label": explicit_null, member: None}, requests)

    def test_explicit_null_instead_of_absence_fails(self):
        for route, field in (("record-conformance-note", "response.note"), ("nullable", "data[].note")):
            def tamper(fake, method, path, role, status, body):
                if path == f"/api/conformance/{route}":
                    value = body["response"] if route == "record-conformance-note" else body["data"][1]
                    value["note"] = None
                return status, body

            with self.subTest(field=field), self.assertRaisesRegex(AssertionError, re.escape(field)):
                self.run_contract(tamper=tamper)

    def test_reordered_nullable_rows_fail(self):
        def tamper(fake, method, path, role, status, body):
            if path == "/api/conformance/nullable":
                body["data"].reverse()
            return status, body

        with self.assertRaisesRegex(AssertionError, r"data\[\]\.id"):
            self.run_contract(tamper=tamper)

    def test_exact_temporal_spelling_is_required(self):
        for label, replacement in (("utc-whole-second", "2026-12-31T23:59:59+00:00"),
                                   ("nanoseconds", "2026-03-04T05:06:07.1234567Z")):
            def tamper(fake, method, path, role, status, body):
                response = body.get("response", {})
                if path.endswith("/schedule-conformance-slot") and response.get("label") == label:
                    response["at"] = replacement
                return status, body

            with self.subTest(label=label), self.assertRaisesRegex(AssertionError, r"response\.at"):
                self.run_contract(tamper=tamper)

    def test_kotlin_default_divergence_must_be_declared_and_fire(self):
        key = ("kotlin-default", "kotlin", "omitted-channel", "response.channel")
        without_default = {entry: result for entry, result in contract.EXPECTED_DIVERGENCES.items() if entry != key}
        with patch.object(contract, "EXPECTED_DIVERGENCES", without_default), \
                self.assertRaisesRegex(AssertionError, r"unlisted divergence.*omitted-channel.*response\.channel"):
            self.run_contract()

        def tamper(fake, method, path, role, status, body):
            if path.endswith("/apply-conformance-default") and body.get("response", {}).get("label") == "omitted":
                del body["response"]["channel"]
            return status, body

        with self.assertRaisesRegex(AssertionError, r"stale divergence.*omitted-channel.*response\.channel"):
            self.run_contract(tamper=tamper)

    def test_rejected_temporal_command_must_not_run(self):
        def tamper(fake, method, path, role, status, body):
            if path.endswith("/schedule-conformance-slot") and status == 400:
                fake.ledger["slot"] += 1
            return status, body

        with self.assertRaisesRegex(AssertionError, "ledgerDelta"):
            self.run_contract(tamper=tamper)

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

    def test_observable_lifecycle_records_frames_gauge_and_rounds(self):
        for host in contract.HOSTS:
            with self.subTest(host=host):
                _, evidence, _ = self.run_contract(host=host)
                named = {entry["name"]: entry for entry in evidence}
                self.assertEqual([0, 1], [named[name]["json"]["data"][0]["revision"] for name in ("first-frame", "second-frame")])
                self.assertEqual(1, named["gauge-closed"]["rounds"])
                self.assertEqual(0, named["gauge-closed"]["json"]["data"]["live"])
                self.assertEqual(host == "java", bool(named["first-frame"]["skippedLines"]))

    def test_data_frame_split_across_data_lines_still_parses(self):
        for host in contract.HOSTS:
            with self.subTest(host=host):
                cases, _, _ = self.run_contract(host=host, split_frames=True)
                self.assertEqual(list(contract.CASES), cases)

    def frame_mutation(self, exchange, mutate, pattern, host="kotlin"):
        def tamper_frame(fake, name, body):
            return mutate(body) if name == exchange else body

        with self.assertRaisesRegex(AssertionError, pattern):
            self.run_contract(host=host, tamper_frame=tamper_frame)

    def test_stream_response_mutations_fail(self):
        for label, stream in (
            ("media type", {"headers": {"Content-Type": "text/plain", "Cache-Control": "no-cache"}}),
            ("cache policy", {"headers": {"Content-Type": "text/event-stream", "Cache-Control": "max-age=60"}}),
            ("status", {"status": 403}),
        ):
            with self.subTest(label), self.assertRaisesRegex(AssertionError, r"unlisted divergence .*'subscribe'"):
                self.run_contract(stream=stream)

    def test_missing_or_ended_first_frame_fails_naming_the_exchange(self):
        self.frame_mutation("first-frame", lambda body: None, "first-frame: no frame within")
        with self.assertRaisesRegex(AssertionError, "first-frame: stream ended"):
            self.run_contract(stream={"eof": True}, tamper_frame=lambda fake, name, body: None)

    def test_frame_payload_mutations_fail(self):
        def stale(body):
            body["data"][0]["revision"] = 0
            return body

        def with_change_set(body):
            body["changeSet"] = {"added": []}
            return body

        def other_correlation(body):
            body["correlationId"] = ID
            return body

        self.frame_mutation("second-frame", stale, r"unlisted divergence .*'second-frame', 'data\[\]\.revision'")
        self.frame_mutation("first-frame", with_change_set, r"unlisted divergence .*'first-frame', 'changeSet'")
        for host in ("kotlin", "java"):
            self.frame_mutation("first-frame", other_correlation,
                                r"unlisted divergence .*'first-frame', 'correlationId'", host)

    def test_dotnet_echoing_the_request_correlation_makes_divergence_stale(self):
        def echo(body):
            body["correlationId"] = contract.CORRELATION
            return body

        self.frame_mutation("second-frame", echo, r"stale divergence .*'second-frame', 'correlationId'", "dotnet")

    def test_dotnet_reporting_the_row_count_makes_total_divergence_stale(self):
        def counted(body):
            body["paging"]["totalItems"] = 1
            return body

        self.frame_mutation("first-frame", counted, r"stale divergence .*'first-frame', 'paging\.totalItems'", "dotnet")

    def test_jvm_unpaged_total_is_an_unlisted_divergence(self):
        def unpaged(body):
            body["paging"]["totalItems"] = 0
            return body

        self.frame_mutation("second-frame", unpaged, r"unlisted divergence .*'second-frame', 'paging\.totalItems'", "java")

    def test_gauge_that_never_returns_to_zero_fails_within_the_time_limit(self):
        clock = [0.0]
        fake_time = SimpleNamespace(monotonic=lambda: clock[0], sleep=lambda seconds: clock.__setitem__(0, clock[0] + seconds))
        with patch.object(contract, "time", fake_time), \
                self.assertRaisesRegex(AssertionError, r"unlisted divergence .*'gauge-closed', 'live'"):
            self.run_contract(host="java", leak=True)
        self.assertLessEqual(clock[0], contract.POLL_LIMIT + contract.POLL_INTERVAL)

    def test_gauge_above_one_while_open_fails(self):
        with self.assertRaisesRegex(AssertionError, r"unlisted divergence .*'gauge-open', 'live'"):
            self.run_contract(extra_live=1)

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
