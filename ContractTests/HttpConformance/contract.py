# Copyright (c) Cratis. All rights reserved.
# Licensed under the MIT license. See LICENSE file in the project root for full license information.
"""Selected HTTP contracts, independently asserted for each real host.

Identifiers are checked by relationship, not normalized into an invented byte-equality claim.
Extra envelope fields and framework error text remain in the raw evidence but are not equalized.

The conformance cases compare a declared projection of each raw response body against one common
contract. A host may differ from it only through an entry in EXPECTED_DIVERGENCES, which names the
exact observed value and the pinned source line that explains it. Neither side is ever rewritten.
"""

import base64
import json
import re
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.parse import quote, urlparse
from uuid import UUID


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def urlopen(request, timeout):
    return build_opener(ProxyHandler({}), NoRedirect()).open(request, timeout=timeout)


def expect_equal(expected, actual, label):
    if json.dumps(expected, sort_keys=True) != json.dumps(actual, sort_keys=True):
        raise AssertionError(f"{label}: expected {expected!r}, received {actual!r}")


def success(exchange):
    expect_equal(200, exchange["status"], "HTTP success")
    body = exchange["json"]
    for name, expected in (("isSuccess", True), ("isAuthorized", True), ("isValid", True), ("hasExceptions", False)):
        expect_equal(expected, body[name], name)
    expect_equal([], body["validationResults"], "validationResults")
    expect_equal([], body["exceptionMessages"], "exceptionMessages")
    UUID(body["correlationId"])
    if exchange["method"] == "QUERY":
        expect_equal("no-store", exchange["cacheControl"], "QUERY cache policy")
    return body


HOSTS = ("dotnet", "kotlin", "java")
CASES = ("initial-empty-query", "typed-command-response", "get-query-arguments", "structured-query-arguments",
         "enumerable-query-envelope", "validate-without-side-effects", "command-response-and-persisted-state",
         "malformed-input-no-side-effects", "unknown-route-status",
         "custom-command-validation", "validation-rejection", "anonymous-denial", "authorized-denial",
         "malformed-query-conversion")
COUNTERS = ("register", "authenticated", "admin", "echo")
MISSING = "<absent>"
MALFORMED_MESSAGE = "The request is malformed."
REDACTED_MESSAGE = "An internal error occurred while processing the request. See server logs for details."


def unchanged():
    return {name: 0 for name in COUNTERS}


def counted(name):
    return dict(unchanged(), **{name: 1})


def accepted(counter):
    return {"status": 200, "isSuccess": True, "isAuthorized": True, "isValid": True, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].message": [], "ledgerDelta": counted(counter)}


def denied():
    return {"status": 403, "isSuccess": False, "isAuthorized": False, "isValid": True, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].message": [], "ledgerDelta": unchanged()}


def name_required():
    return {"status": 400, "isSuccess": False, "isAuthorized": True, "isValid": False, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].severity": [3],
            "validationResults[].message": ["A name is required."], "validationResults[].members": [["name"]],
            "validationResults[].reason": ["rule"], "ledgerDelta": unchanged()}


def malformed_query():
    return {"status": 400, "isSuccess": False, "isAuthorized": True, "isValid": False, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].message": [MALFORMED_MESSAGE],
            "validationResults[].reason": ["malformedRequest"], "ledgerDelta": unchanged()}


# The common contract per (case, exchange): the fields compared exactly, read from the raw response body.
# "status" is the HTTP status, "ledgerDelta" the change in the conformance ledger across the request, and
# "a[].b" the list of field b over the items of array a. Everything else stays raw-only evidence.
COMMON = {
    ("custom-command-validation", "validate-blank-name"): name_required(),
    ("validation-rejection", "execute-blank-name"): name_required(),
    ("validation-rejection", "execute-named"): accepted("register"),
    ("anonymous-denial", "anonymous-caller"): denied(),
    ("anonymous-denial", "authenticated-caller"): accepted("authenticated"),
    ("authorized-denial", "caller-without-role"): denied(),
    ("authorized-denial", "caller-with-role"): accepted("admin"),
    ("malformed-query-conversion", "get-non-numeric-argument"): malformed_query(),
    ("malformed-query-conversion", "query-non-numeric-paging"): malformed_query(),
}

ARC_22_14_0 = "Cratis.Arc 22.14.0 (Arc tag v22.14.0)"
_NET_GET_CONVERSION = (ARC_22_14_0 + ": ConverterExtensions.cs:95-125 ConvertToUnderlyingType catches the int parse "
                       "failure and returns default(int); QueryStringQueryRequestReader.cs keeps the non-null 0, so "
                       "the query performer runs with value 0.")
_NET_PAGING_ERROR = (ARC_22_14_0 + ": BodyQueryRequestReader.cs deserializes QueryRequestEnvelope.cs PagingRequest(int Page, "
                     "int PageSize); QueryEndpointMapper.cs catches the JsonException as QueryResult.Error and "
                     "ExceptionDetailRedactor.cs:25,41-42 replaces the messages because ExposeExceptionDetails=false.")
_NET_ERROR_STATUS = (ARC_22_14_0 + ": EndpointRouteHelper.cs:91-101 maps an authorized, valid, unsuccessful "
                     "result to 500 InternalServerError.")

# (case, host, exchange, field) -> (observed value, reason). Every entry must fire on every run.
EXPECTED_DIVERGENCES = {
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "status"): (200, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "isSuccess"): (True, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "isValid"): (True, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "validationResults[].message"): ([], _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "validationResults[].reason"): ([], _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "ledgerDelta"): (counted("echo"), _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "status"): (500, _NET_ERROR_STATUS),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "isValid"): (True, _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "hasExceptions"): (True, _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "exceptionMessages"): ([REDACTED_MESSAGE], _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "validationResults[].message"): ([], _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "validationResults[].reason"): ([], _NET_PAGING_ERROR),
}

SOURCE_CITATION = re.compile(r"[A-Za-z]+\.(cs|kt|java):\d+")


def same(expected, actual):
    return json.dumps(expected, sort_keys=True) == json.dumps(actual, sort_keys=True)


def validate_divergences(divergences=None, common=None):
    divergences = EXPECTED_DIVERGENCES if divergences is None else divergences
    common = COMMON if common is None else common
    for (case, exchange), fields in common.items():
        if case not in CASES or not fields:
            raise ValueError(f"Common contract for unknown case or without fields: {(case, exchange)!r}")
    for key, entry in divergences.items():
        if not isinstance(key, tuple) or len(key) != 4:
            raise ValueError(f"Divergence key must be (case, host, exchange, field): {key!r}")
        case, host, exchange, field = key
        if case not in CASES:
            raise ValueError(f"Divergence names unknown case: {key!r}")
        if host not in HOSTS:
            raise ValueError(f"Divergence names unknown host: {key!r}")
        if (case, exchange) not in common:
            raise ValueError(f"Divergence names unknown exchange: {key!r}")
        if field not in common[(case, exchange)]:
            raise ValueError(f"Divergence names a field outside the projection: {key!r}")
        if not isinstance(entry, tuple) or len(entry) != 2:
            raise ValueError(f"Divergence must be (value, reason): {key!r}")
        value, reason = entry
        if not isinstance(reason, str) or len(reason.strip()) < 20 or not SOURCE_CITATION.search(reason):
            raise ValueError(f"Divergence reason must cite a pinned source line: {key!r}")
        if same(value, common[(case, exchange)][field]):
            raise ValueError(f"Divergence value equals the common contract: {key!r}")


def project(status, body, field):
    if field == "status":
        return status
    if not isinstance(body, dict):
        return MISSING
    if field.count("[].") == 1:
        array, member = field.split("[].")
        items = body.get(array, MISSING)
        if not isinstance(items, list):
            return MISSING
        return [item.get(member, MISSING) if isinstance(item, dict) else MISSING for item in items]
    return body.get(field, MISSING)


def observe(exchange, fields):
    """Projects the raw response text, never a previously parsed copy."""
    try:
        body = json.loads(exchange["body"])
    except ValueError:
        body = None
    return {field: project(exchange["status"], body, field) for field in fields if field != "ledgerDelta"}


def check(case, host, exchange, observed, fired):
    for field, common in COMMON[(case, exchange)].items():
        key = (case, host, exchange, field)
        actual = observed.get(field, MISSING)
        if key in EXPECTED_DIVERGENCES:
            value, _ = EXPECTED_DIVERGENCES[key]
            if same(common, actual):
                raise AssertionError(f"stale divergence {key!r}: the host now matches the common contract {common!r}")
            if not same(value, actual):
                raise AssertionError(f"listed divergence {key!r}: expected {value!r}, received {actual!r}")
            fired.append(key)
        elif not same(common, actual):
            raise AssertionError(f"unlisted divergence {key!r}: common contract {common!r}, received {actual!r}")


def principal(role):
    document = {"identityProvider": "conformance", "userId": "conformance-user", "userDetails": "Conformance User",
                "userRoles": [role], "claims": []}
    return {"x-ms-client-principal": base64.b64encode(json.dumps(document, separators=(",", ":")).encode()).decode(),
            "x-ms-client-principal-id": "conformance-user",
            "x-ms-client-principal-name": "Conformance User"}


validate_divergences()


def exercise(origin, exchanges, host, fired):
    if host not in HOSTS:
        raise ValueError(f"Unknown conformance host: {host!r}")
    parsed = urlparse(origin)
    if parsed.scheme != "http" or parsed.hostname != "127.0.0.1" or not parsed.port or parsed.path not in ("", "/"):
        raise ValueError("Conformance host must be an explicit loopback HTTP origin")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError("Unexpected origin components")
    cases = []

    def send(name, method, path, payload=None, raw=None, headers=None):
        data = raw if raw is not None else None if payload is None else json.dumps(payload).encode()
        request = Request(origin + path, data=data, method=method,
                          headers={"Content-Type": "application/json", "Accept": "application/json", **(headers or {})})
        try:
            response = urlopen(request, timeout=20)
        except HTTPError as error:
            response = error
        with response:
            content = response.read(1_000_001)
            if len(content) > 1_000_000:
                raise ValueError("Oversized conformance response")
            text = content.decode("utf-8")
            try:
                body = json.loads(text)
            except ValueError:
                body = None
            result = {"name": name, "method": method, "path": path, "request": payload,
                      "rawRequest": raw.decode() if raw is not None else None,
                      "requestHeaders": sorted(headers or {}),
                      "status": response.status, "body": text, "json": body,
                      "contentType": response.headers.get("Content-Type"), "cacheControl": response.headers.get("Cache-Control")}
            exchanges.append(result)
            return result

    def snapshot(name, method="GET", expected=None):
        body = success(send(name, method, "/api/tasks", {"arguments": {}} if method == "QUERY" else None))
        rows = body["data"]
        if not isinstance(rows, list) or any(not isinstance(value, dict) for value in rows):
            raise AssertionError("Expected query data to be an array of task objects")
        expect_equal(sorted(expected or [], key=lambda value: value['id']), sorted(rows, key=lambda value: value['id']), "Complete task snapshot")

    snapshot("initial-list", expected=[])
    cases.append("initial-empty-query")

    tasks = []
    for index, title in enumerate(("HTTP parity task", "Distinct second task")):
        body = success(send(f"create-{index}", "POST", "/api/create-task", {"title": title}))
        identifier = body["response"]["id"]
        UUID(identifier)
        expect_equal({"id": identifier, "title": title}, body["response"], "Typed command response")
        tasks.append({"id": identifier, "title": title, "completed": False})
    if tasks[0]['id'] == tasks[1]['id']:
        raise AssertionError("Distinct creates must yield different identities")
    cases.append("typed-command-response")

    for index, task in enumerate(tasks):
        body = success(send(f"read-get-{index}", "GET", "/api/tasks/by-id?id=" + quote(task['id'])))
        expect_equal(task, body["data"], "GET identifier selects requested task")
    cases.append("get-query-arguments")
    for index, task in enumerate(reversed(tasks)):
        body = success(send(f"read-query-{index}", "QUERY", "/api/tasks/by-id", {"arguments": {"id": task['id']}}))
        expect_equal(task, body["data"], "QUERY identifier selects requested task")
    cases.append("structured-query-arguments")

    snapshot("list-query", "QUERY", tasks)
    cases.append("enumerable-query-envelope")
    validation = success(send("validate", "POST", "/api/create-task/validate", {"title": "Validation does not execute"}))
    if validation.get("response") is not None:
        raise AssertionError("Validation must not produce a handler response")
    snapshot("list-after-validate", expected=tasks)
    cases.append("validate-without-side-effects")

    tasks[0] = dict(tasks[0], completed=True)
    body = success(send("complete", "POST", "/api/complete-task", {"taskId": tasks[0]['id']}))
    expect_equal(tasks[0], body["response"], "Typed completion response")
    snapshot("list-after-completed", expected=tasks)
    cases.append("command-response-and-persisted-state")

    malformed = send("malformed-json", "POST", "/api/create-task", raw=b'{"title":')
    expect_equal(400, malformed["status"], "Malformed JSON status")
    rejected = malformed["json"]
    expect_equal(False, rejected["isSuccess"], "Malformed result")
    expect_equal(False, rejected["isValid"], "Malformed validation")
    expect_equal(False, rejected["hasExceptions"], "Malformed command is validation, not an exception")
    expect_equal([], rejected["exceptionMessages"], "No parser exception details")
    expect_equal("", rejected["exceptionStackTrace"], "No parser stack trace")
    expect_equal(["malformedRequest"], [v["reason"] for v in rejected["validationResults"]], "Malformed classification")
    snapshot("list-after-malformed", expected=tasks)
    cases.append("malformed-input-no-side-effects")

    missing = send("unknown-route", "GET", "/api/nonexistent-conformance-route")
    expect_equal(404, missing["status"], "Unknown route")
    cases.append("unknown-route-status")

    def ledger(name):
        data = success(send(name, "GET", "/api/conformance/ledger"))["data"]
        if not isinstance(data, dict) or sorted(data) != sorted(COUNTERS) or \
                any(type(data[counter]) is not int for counter in COUNTERS):
            raise AssertionError(f"Ledger probe must return exactly the integer counters {COUNTERS!r}: {data!r}")
        return data

    def conformant(case, name, method, path, payload=None, headers=None):
        before = ledger(f"{name}-ledger-before")
        exchange = send(name, method, path, payload, headers=headers)
        after = ledger(f"{name}-ledger-after")
        observed = observe(exchange, COMMON[(case, name)])
        observed["ledgerDelta"] = {counter: after[counter] - before[counter] for counter in COUNTERS}
        check(case, host, name, observed, fired)

    register = "/api/conformance/register-conformance-item"
    conformant("custom-command-validation", "validate-blank-name", "POST", register + "/validate", {"name": ""})
    cases.append("custom-command-validation")

    conformant("validation-rejection", "execute-blank-name", "POST", register, {"name": ""})
    conformant("validation-rejection", "execute-named", "POST", register, {"name": "accepted"})
    cases.append("validation-rejection")

    authenticated = "/api/conformance/authenticated-conformance-command"
    conformant("anonymous-denial", "anonymous-caller", "POST", authenticated, {"note": "anonymous"})
    conformant("anonymous-denial", "authenticated-caller", "POST", authenticated, {"note": "authenticated"},
               principal("conformance-user"))
    cases.append("anonymous-denial")

    admin = "/api/conformance/admin-conformance-command"
    conformant("authorized-denial", "caller-without-role", "POST", admin, {"note": "user"}, principal("conformance-user"))
    conformant("authorized-denial", "caller-with-role", "POST", admin, {"note": "admin"}, principal("conformance-admin"))
    cases.append("authorized-denial")

    conformant("malformed-query-conversion", "get-non-numeric-argument", "GET", "/api/conformance/echo?value=not-a-number")
    conformant("malformed-query-conversion", "query-non-numeric-paging", "QUERY", "/api/conformance/echo",
               {"arguments": {"value": 1}, "paging": {"page": "x", "pageSize": 1}})
    cases.append("malformed-query-conversion")
    if tuple(cases) != CASES:
        raise AssertionError(f"Case order drifted: {cases!r}")
    return cases
