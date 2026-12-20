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
import socket
import time
from http.client import HTTPConnection
from threading import Timer
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.parse import quote, urlparse
from uuid import UUID


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def urlopen(request, timeout):
    return build_opener(ProxyHandler({}), NoRedirect()).open(request, timeout=timeout)


class HttpStream:
    """A server-sent event response read line by line; close() sends FIN at once."""

    def __init__(self, connection, response, sock):
        self.connection = connection
        self.response = response
        self.sock = sock
        self.status = response.status
        self.headers = response.headers

    def readline(self, deadline):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError
        # A socket timeout only bounds inactivity, not a buffered/chunked readline fed by a trickle.
        timer = Timer(remaining, self.shutdown)
        timer.daemon = True
        timer.start()
        try:
            return self.response.readline(65536)
        finally:
            timer.cancel()
            if time.monotonic() >= deadline:
                raise TimeoutError from None

    def shutdown(self):
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

    def close(self):
        try:
            self.response.close()
            self.shutdown()
        finally:
            self.connection.close()


def open_stream(origin, path, headers, timeout):
    parsed = urlparse(origin)
    connection = HTTPConnection(parsed.hostname, parsed.port, timeout=timeout)
    try:
        connection.request("GET", path, headers=headers)
        # getresponse() may detach this socket for a Connection: close response.
        sock = connection.sock
        return HttpStream(connection, connection.getresponse(), sock)
    except BaseException:
        connection.close()
        raise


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
         "malformed-query-conversion", "nullable-presence", "omitted-non-nullable", "kotlin-default",
         "null-query-fields", "temporal-offset-wire", "temporal-input-rejection",
         "paged-sorting-get", "paged-sorting-query", "out-of-range-page", "rejected-paging-sorting",
         "observable-sse-lifecycle", "observable-plain-snapshot", "observable-emission-guards",
         "observable-unauthorized-subscribe", "observable-slow-consumer")
COUNTERS = ("register", "authenticated", "admin", "echo", "note", "defaulted", "slot", "ranked", "secured")
RANKED = {"a": ("Aspen", 30), "b": ("Birch", 10), "c": ("Cedar", 50), "d": ("Dogwood", 20), "e": ("Elm", 40)}
# The live gauge is not a counter: it rises while a subscription is open and falls when it ends.
GAUGE = "live"
REVISIONS_EVALUATED = "revisionsEvaluated"
CORRELATION = "7f3c9a52-4b1e-4c6d-9a0e-5d2b8e1f3a47"
ZERO_CORRELATION = "00000000-0000-0000-0000-000000000000"
FRAME_TIMEOUT = 10
POLL_LIMIT = 20
POLL_INTERVAL = 0.5
MAX_FRAME_BYTES = 1_048_576
SLOW_BASE = 1000
BURST = 24
BURST_LAST = SLOW_BASE + BURST
SENTINEL = BURST_LAST + 1
WAIT_FOR_FIRST_RESULT = "?waitForFirstResult=true&waitForFirstResultTimeout=5"
MISSING = "<absent>"
MALFORMED_MESSAGE = "The request is malformed."
MALFORMED_BODY_MESSAGE = "The request body could not be read or is not valid for this command."
REDACTED_MESSAGE = "An internal error occurred while processing the request. See server logs for details."


def unchanged():
    return {name: 0 for name in COUNTERS}


def counted(name):
    return dict(unchanged(), **{name: 1})


def accepted(counter=None):
    return {"status": 200, "isSuccess": True, "isAuthorized": True, "isValid": True, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].message": [],
            "ledgerDelta": unchanged() if counter is None else counted(counter)}


def echoed(counter, **response_fields):
    return {**accepted(counter), "validationResults[].reason": [],
            **{f"response.{field}": value for field, value in response_fields.items()}}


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


def malformed_body():
    return {**malformed_query(), "validationResults[].message": [MALFORMED_BODY_MESSAGE]}


def slot_echo(label, at, day="2026-03-04", length=MISSING):
    return echoed("slot", label=label, at=at, day=day, length=length)


def rejected_slot():
    return {**malformed_body(), "response.label": MISSING, "response.at": MISSING,
            "response.day": MISSING, "response.length": MISSING}


_RANKED_ROW_FIELDS = ("data[].id", "data[].title", "data[].rank")


def ranked_paging(page, size, total):
    return {"paging.page": page, "paging.size": size, "paging.totalItems": total,
            "paging.totalPages": (total + size - 1) // size if size else 0}


def ranked_page(ids, page, size, total=5):
    return {**accepted("ranked"), **ranked_paging(page, size, total),
            "data[].id": list(ids), "data[].title": [RANKED[row][0] for row in ids],
            "data[].rank": [RANKED[row][1] for row in ids]}


def rejected_ranked():
    return {**malformed_query(), **ranked_paging(0, 0, 0), **dict.fromkeys(_RANKED_ROW_FIELDS, MISSING)}


def live_frame(revision, row="live"):
    return {"isSuccess": True, "isAuthorized": True, "isValid": True, "hasExceptions": False, "exceptionMessages": [],
            "validationResults[].message": [], "data[].id": [row], "data[].revision": [revision], "changeSet": None,
            "correlationId": CORRELATION, "paging.page": 0, "paging.size": 0, "paging.totalItems": 1}


def denied_frame():
    return {"isSuccess": False, "isAuthorized": False, "isValid": True, "hasExceptions": False,
            "exceptionMessages": [], "validationResults[].message": [], "data": None, "correlationId": CORRELATION}


def not_ready():
    return {"status": 202, "isReady": False, "isAuthorized": True, "hasExceptions": False, "ledgerDelta": unchanged()}


def trigger_accepted():
    return {key: value for key, value in accepted().items() if key != "ledgerDelta"}


def subscribed():
    return {"status": 200, "mediaType": "text/event-stream", "cacheControl.noCache": True}


def gauge(value):
    return {"status": 200, GAUGE: value, "ledgerDelta": unchanged()}


# The common contract per (case, exchange): the fields compared exactly, read from the raw response body.
# "status" is the HTTP status, "ledgerDelta" the change in the conformance ledger across the request,
# "a.b" an object member, and "a[].b" the list of field b over the items of array a.
# Everything else stays raw-only evidence.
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
    ("nullable-presence", "omitted-note"): echoed("note", label="absent", note=MISSING),
    ("nullable-presence", "null-note"): echoed("note", label="explicit-null", note=MISSING),
    ("nullable-presence", "present-note"): echoed("note", label="present", note="first note"),
    ("omitted-non-nullable", "omitted-label"): echoed("note", label=MISSING, note="no label"),
    ("kotlin-default", "omitted-channel"): echoed("defaulted", label="omitted", channel=MISSING),
    ("kotlin-default", "explicit-channel"): echoed("defaulted", label="explicit", channel="priority"),
    ("kotlin-default", "null-channel"): echoed("defaulted", label="null", channel=MISSING),
    ("null-query-fields", "nullable-rows"): {
        **accepted(), "data[].id": ["full", "sparse"], "data[].note": ["present", MISSING],
        "data[].count": [2, MISSING], "data[].day": ["2026-03-04", MISSING],
    },
    ("temporal-offset-wire", "offset-fraction"): slot_echo("offset-fraction", "2026-03-04T03:06:07.1234567Z"),
    ("temporal-offset-wire", "utc-whole-second"): slot_echo("utc-whole-second", "2026-12-31T23:59:59Z", "2026-12-31"),
    ("temporal-offset-wire", "nanoseconds"): slot_echo("nanoseconds", "2026-03-04T05:06:07.123456789Z"),
    ("temporal-input-rejection", "impossible-date"): rejected_slot(),
    ("temporal-input-rejection", "unparseable-instant"): rejected_slot(),
    ("temporal-input-rejection", "offsetless-instant"): rejected_slot(),
    ("temporal-input-rejection", "iso-duration"): slot_echo("iso-duration", "2026-03-04T05:06:07Z", length="PT1H30M0.5S"),
    ("temporal-input-rejection", "constant-timespan"): rejected_slot(),
    ("paged-sorting-get", "get-title-asc-first-page"): ranked_page("ab", 0, 2),
    ("paged-sorting-get", "get-rank-desc-last-page"): ranked_page("b", 2, 2),
    ("paged-sorting-get", "get-client-sort-key"): ranked_page("cea", 0, 3),
    ("paged-sorting-query", "query-title-desc-second-page"): ranked_page("cb", 1, 2),
    ("paged-sorting-query", "query-rank-asc-unpaged"): ranked_page("bdaec", 0, 0),
    ("out-of-range-page", "get-page-beyond-end"): ranked_page("", 9, 2),
    ("rejected-paging-sorting", "get-negative-page"): rejected_ranked(),
    ("rejected-paging-sorting", "get-unknown-sort-direction"): rejected_ranked(),
    ("rejected-paging-sorting", "query-unknown-sort-field"): {
        **rejected_ranked(), "status": 500, "isValid": True, "hasExceptions": True,
        "exceptionMessages": [REDACTED_MESSAGE], "validationResults[].message": [],
        "validationResults[].reason": [], "ledgerDelta": counted("ranked"),
    },
    ("observable-sse-lifecycle", "subscribe"): subscribed(),
    ("observable-sse-lifecycle", "first-frame"): live_frame(0),
    ("observable-sse-lifecycle", "gauge-open"): gauge(1),
    ("observable-sse-lifecycle", "trigger"): trigger_accepted(),
    ("observable-sse-lifecycle", "second-frame"): live_frame(1),
    ("observable-sse-lifecycle", "gauge-closed"): gauge(0),
    ("observable-plain-snapshot", "snapshot-set"): trigger_accepted(),
    ("observable-plain-snapshot", "snapshot-not-ready"): not_ready(),
    ("observable-plain-snapshot", "snapshot-wait"): {"status": 200, **live_frame(7)},
    ("observable-plain-snapshot", "snapshot-gauge"): gauge(0),
    ("observable-emission-guards", "subscribe"): subscribed(),
    ("observable-emission-guards", "first-frame"): live_frame(0, "guarded"),
    ("observable-emission-guards", "gauge-open"): gauge(1),
    ("observable-emission-guards", "suppress-trigger"): trigger_accepted(),
    ("observable-emission-guards", "revision-suppressed"): {REVISIONS_EVALUATED: [{"revision": 1, "verdict": "suppress"}]},
    ("observable-emission-guards", "allow-trigger"): trigger_accepted(),
    ("observable-emission-guards", "allowed-frame"): live_frame(2, "guarded"),
    ("observable-emission-guards", "revision-allowed"): {REVISIONS_EVALUATED: [{"revision": 2, "verdict": "allow"}]},
    ("observable-emission-guards", "deny-trigger"): trigger_accepted(),
    ("observable-emission-guards", "denied-frame"): denied_frame(),
    ("observable-emission-guards", "revision-denied"): {REVISIONS_EVALUATED: [{"revision": 3, "verdict": "deny"}]},
    ("observable-emission-guards", "stream-ended"): {"ended": True},
    ("observable-emission-guards", "gauge-closed"): gauge(0),
    ("observable-emission-guards", "guarded-snapshot"): {
        "status": 403, "isAuthorized": False, "isSuccess": False, "data[].revision": MISSING,
    },
    ("observable-unauthorized-subscribe", "anonymous-subscribe"): {
        "status": 200, "mediaType": "text/event-stream", "isAuthorized": False, "isSuccess": False,
        "hasExceptions": False, "correlationId": CORRELATION, "ended": True, "ledgerDelta": unchanged(),
    },
    ("observable-unauthorized-subscribe", "anonymous-snapshot"): denied(),
    ("observable-unauthorized-subscribe", "authenticated-snapshot"): {
        "status": 200, **live_frame(0, "secured"), "ledgerDelta": counted("secured"),
    },
    ("observable-slow-consumer", "baseline-set"): trigger_accepted(),
    ("observable-slow-consumer", "slow-subscribe"): subscribed(),
    ("observable-slow-consumer", "slow-first-frame"): live_frame(SLOW_BASE),
    ("observable-slow-consumer", "slow-gauge-open"): gauge(1),
    ("observable-slow-consumer", "burst"): trigger_accepted(),
    ("observable-slow-consumer", "slow-gauge-behind"): gauge(1),
    ("observable-slow-consumer", "latest-frame"): live_frame(BURST_LAST),
    ("observable-slow-consumer", "caught-up"): {"lastRevision": BURST_LAST, "withinBurst": True, "ordered": True},
    ("observable-slow-consumer", "sentinel"): trigger_accepted(),
    ("observable-slow-consumer", "sentinel-frame"): live_frame(SENTINEL),
    ("observable-slow-consumer", "slow-gauge-closed"): gauge(0),
}

ARC_22_14_0 = "Cratis.Arc 22.14.0 (Arc tag v22.14.0)"
_NET_GET_CONVERSION = (ARC_22_14_0 + ": ConverterExtensions.cs:95-125 ConvertToUnderlyingType catches the int parse "
                       "failure and returns default(int); QueryStringQueryRequestReader.cs keeps the non-null 0, so "
                       "the query performer runs with value 0.")
_NET_PAGING_ERROR = (ARC_22_14_0 + ": BodyQueryRequestReader.cs deserializes QueryRequestEnvelope.cs PagingRequest(int Page, "
                     "int PageSize); QueryEndpointMapper.cs catches the JsonException as QueryResult.Error and "
                     "ExceptionDetailRedactor.cs:25,41-42 replaces the messages because ExposeExceptionDetails=false.")

_KOTLIN_INSTANTIATOR = "jackson-module-kotlin 3.3.1 KotlinValueInstantiator"
_KOTLIN_MISSING = (_KOTLIN_INSTANTIATOR + ".kt:73-80,86-101 rejects the absent non-null parameter; "
                   "ArcWebAutoConfiguration.kt:874-889 maps it to a malformed body.")
_KOTLIN_DEFAULT = (_KOTLIN_INSTANTIATOR + ".kt:73-74 skips the missing optional parameter, "
                   "leaving the Kotlin constructor to supply its default.")
_KOTLIN_NULL = (_KOTLIN_INSTANTIATOR + ".kt:60-70,86-101 rejects explicit null for a non-null parameter "
                "with NullIsSameAsDefault off (KotlinFeature.kt:25); ArcWebAutoConfiguration.kt:874-889 rejects the body.")
_STJ = "System.Text.Json (net10.0 10.0.11)"
_NET_OFFSET = (_STJ + " DateTimeOffsetConverter.cs:11-18 uses the round-trip writer; "
               "JsonWriterHelper.Date.cs:24-30,88-97 keeps the numeric offset, including +00:00.")
_NET_FRACTION = _NET_OFFSET + " JsonHelpers.Date.cs:308-323 reads at most seven fractional digits into ticks."
_NET_OFFSETLESS = (_STJ + " JsonHelpers.Date.cs:89-95 interprets an offsetless DateTimeOffset as local time "
                   "and run.py pins TZ=UTC; DateTimeOffsetConverter.cs:16-18 writes the numeric UTC offset.")
_NET_ISO_DURATION = (_STJ + " TimeSpanConverter.cs:62-70 rejects ISO durations with its 'c' parser; "
                     + ARC_22_14_0 + " CommandEndpointMapper.cs:94-103 returns InvalidBody.")
_NET_CONSTANT_TIMESPAN = (_STJ + " TimeSpanConverter.cs:62-70,81-85 reads and writes the constant 'c' format, "
                          "which writes a nonzero fraction with seven digits.")

_NET_CORRELATION = (ARC_22_14_0 + ": ClientObservableSSE.cs:44 creates a bare QueryResult for each frame and "
                    "QueryResult.cs:22 defaults CorrelationId to Guid.Empty, so the request id is not echoed; the JVM "
                    "ObservableQueryPipeline.kt:214 copies the request correlation id onto each frame.")
_NET_LIVE_TOTAL = (ARC_22_14_0 + ": ClientObservableSSE.cs:85 sets each frame's paging from queryContext.TotalItems, "
                   "which nothing sets for a subject emission, so totalItems is zero; the JVM ObservableQueryPipeline.kt:207 "
                   "renders each emission through QueryRenderers.kt:95, whose iterable fallback counts the rows "
                   "(QueryRenderers.kt:127,146), so the one-row frame has totalItems 1.")
_NET_CONTEXT_NOT_SET = (ARC_22_14_0 + ": QueryPipeline.cs:62 sets the AsyncLocal context (QueryContextManager.cs:14-20) "
                        "inside Perform. It does not flow back to QueryEndpointMapper.cs:136-141 after the await, so "
                        "ObservableQueryHandler.cs:134-162 receives QueryContext.cs:24 NotSet. ObservableQueryHttp.cs:150-153 "
                        "copies its zero correlation id into snapshots; ClientObservableSSE.cs:137-144 passes the "
                        "[NotSet] name and empty arguments to guards and ClientObservableSSE.cs:158 uses the zero id "
                        "for the terminal denial. The missing context was fixed in Arc 22.23.0 (commit eeeba8e26) by "
                        "restoring AuthorizedQueryContext before streaming.")
_NET_SNAPSHOT_TOTAL = (ARC_22_14_0 + ": ObservableQueryHttp.cs:150-160 uses queryContext.TotalItems, which stays zero "
                       "for the subject; the JVM ObservableQueryPipeline.kt:196-215 renders the row and counts it.")
_NET_SNAPSHOT_UNGUARDED = (ARC_22_14_0 + ": ObservableQueryHandler.cs:155-162 calls ObservableQueryHttp.cs:61-127 "
                           "without an emission guard; ClientObservableSSE.cs:95 applies it only on the SSE path. "
                           "The JVM ObservableQueryPipeline.kt:117-139,171-177 guards the snapshot too; "
                           "fixed after 22.14.0 in Cratis/Arc#3176.")
_NET_FILTERS_FIRST = (ARC_22_14_0 + ": QueryEndpointMapper.cs:129-149 ProcessQuery runs the query pipeline before "
                      "selecting the transport, so it writes the denied result as 403 JSON; the JVM "
                      "ArcObservableQueryTransport.kt:429,462-463 opens SSE before running the pipeline.")
_NET_SORT_KEY = (ARC_22_14_0 + ": QueryStringQueryRequestReader.cs:16,61-78 looks for sortby; "
                 "AspNetCoreHttpRequestContext.cs:20-22 builds a case-sensitive dictionary, so sortBy is ignored.")
_NET_UNPAGED_TOTAL = (ARC_22_14_0 + ": QueryPipeline.cs:80-83 uses PagingInfo.NotPaged for unpaged queries; "
                      "PagingInfo.cs:17 sets totalItems to zero.")
_NET_PAGE_VALIDATION = (ARC_22_14_0 + ": QueryPipeline.cs:45-52,198-207 validates before performing; "
                         "PageNumberValidator.cs:19 rejects negative pages. QueryResult.cs:125-129 uses "
                         "ValidationResult.Error, which defaults to rule (ValidationResult.cs:72-73).")
_NET_LENIENT_DIRECTION = (ARC_22_14_0 + ": QueryStringQueryRequestReader.cs:61-78 treats any nonempty "
                           "direction other than desc as ascending.")

# Fields changed by accepting a body versus rejecting it as malformed.
_BODY_OUTCOME = ("status", "isSuccess", "isValid", "validationResults[].message", "validationResults[].reason", "ledgerDelta")
_SLOT_OUTCOME = (*_BODY_OUTCOME, "response.label", "response.at", "response.day")


def divergent_fields(case, host, exchange, fields, result, reason):
    return {(case, host, exchange, field): (result[field], reason) for field in fields}


# (case, host, exchange, field) -> (observed value, reason). Every entry must fire on every run.
EXPECTED_DIVERGENCES = {
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "status"): (200, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "isSuccess"): (True, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "isValid"): (True, _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "validationResults[].message"): ([], _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "validationResults[].reason"): ([], _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "get-non-numeric-argument", "ledgerDelta"): (counted("echo"), _NET_GET_CONVERSION),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "isValid"): (True, _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "hasExceptions"): (True, _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "exceptionMessages"): ([REDACTED_MESSAGE], _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "validationResults[].message"): ([], _NET_PAGING_ERROR),
    ("malformed-query-conversion", "dotnet", "query-non-numeric-paging", "validationResults[].reason"): ([], _NET_PAGING_ERROR),
    **divergent_fields("omitted-non-nullable", "kotlin", "omitted-label", (*_BODY_OUTCOME, "response.note"),
                       {**malformed_body(), "response.note": MISSING}, _KOTLIN_MISSING),
    ("kotlin-default", "kotlin", "omitted-channel", "response.channel"): ("standard", _KOTLIN_DEFAULT),
    **divergent_fields("kotlin-default", "kotlin", "null-channel", (*_BODY_OUTCOME, "response.label"),
                       {**malformed_body(), "response.label": MISSING}, _KOTLIN_NULL),
    ("temporal-offset-wire", "dotnet", "offset-fraction", "response.at"): ("2026-03-04T05:06:07.1234567+02:00", _NET_OFFSET),
    ("temporal-offset-wire", "dotnet", "utc-whole-second", "response.at"): ("2026-12-31T23:59:59+00:00", _NET_OFFSET),
    ("temporal-offset-wire", "dotnet", "nanoseconds", "response.at"): ("2026-03-04T05:06:07.1234567+00:00", _NET_FRACTION),
    **divergent_fields("temporal-input-rejection", "dotnet", "offsetless-instant", _SLOT_OUTCOME,
                       slot_echo("offsetless-instant", "2026-03-04T05:06:07+00:00"), _NET_OFFSETLESS),
    **divergent_fields("temporal-input-rejection", "dotnet", "iso-duration", (*_SLOT_OUTCOME, "response.length"),
                       rejected_slot(), _NET_ISO_DURATION),
    **divergent_fields("temporal-input-rejection", "dotnet", "constant-timespan", (*_SLOT_OUTCOME, "response.length"),
                       slot_echo("constant-timespan", "2026-03-04T05:06:07+00:00", length="01:30:00.5000000"),
                       _NET_CONSTANT_TIMESPAN),
    **divergent_fields("paged-sorting-get", "dotnet", "get-client-sort-key", _RANKED_ROW_FIELDS,
                       ranked_page("dae", 0, 3), _NET_SORT_KEY),
    **divergent_fields("paged-sorting-query", "dotnet", "query-rank-asc-unpaged", ("paging.totalItems",),
                       ranked_page("bdaec", 0, 0, total=0), _NET_UNPAGED_TOTAL),
    **divergent_fields("rejected-paging-sorting", "dotnet", "get-negative-page",
                       ("validationResults[].message", "validationResults[].reason"),
                       {"validationResults[].message": ["Page number must be greater than or equal to 0"],
                        "validationResults[].reason": ["rule"]}, _NET_PAGE_VALIDATION),
    **divergent_fields("rejected-paging-sorting", "dotnet", "get-unknown-sort-direction",
                       (*_BODY_OUTCOME, *_RANKED_ROW_FIELDS),
                       {**ranked_page("abcde", 0, 0, total=0), "validationResults[].reason": []}, _NET_LENIENT_DIRECTION),
    ("observable-sse-lifecycle", "dotnet", "first-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-sse-lifecycle", "dotnet", "second-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-sse-lifecycle", "dotnet", "first-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-sse-lifecycle", "dotnet", "second-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-plain-snapshot", "dotnet", "snapshot-wait", "correlationId"): (ZERO_CORRELATION, _NET_CONTEXT_NOT_SET),
    ("observable-plain-snapshot", "dotnet", "snapshot-wait", "paging.totalItems"): (0, _NET_SNAPSHOT_TOTAL),
    ("observable-emission-guards", "dotnet", "first-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-emission-guards", "dotnet", "first-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-emission-guards", "dotnet", "allowed-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-emission-guards", "dotnet", "allowed-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-emission-guards", "dotnet", "denied-frame", "correlationId"): (ZERO_CORRELATION, _NET_CONTEXT_NOT_SET),
    ("observable-emission-guards", "dotnet", "guarded-snapshot", "status"): (200, _NET_SNAPSHOT_UNGUARDED),
    ("observable-emission-guards", "dotnet", "guarded-snapshot", "isAuthorized"): (True, _NET_SNAPSHOT_UNGUARDED),
    ("observable-emission-guards", "dotnet", "guarded-snapshot", "isSuccess"): (True, _NET_SNAPSHOT_UNGUARDED),
    ("observable-emission-guards", "dotnet", "guarded-snapshot", "data[].revision"): ([3], _NET_SNAPSHOT_UNGUARDED),
    ("observable-unauthorized-subscribe", "dotnet", "anonymous-subscribe", "status"): (403, _NET_FILTERS_FIRST),
    ("observable-unauthorized-subscribe", "dotnet", "anonymous-subscribe", "mediaType"): ("application/json", _NET_FILTERS_FIRST),
    ("observable-unauthorized-subscribe", "dotnet", "authenticated-snapshot", "correlationId"): (ZERO_CORRELATION, _NET_CONTEXT_NOT_SET),
    ("observable-unauthorized-subscribe", "dotnet", "authenticated-snapshot", "paging.totalItems"): (0, _NET_SNAPSHOT_TOTAL),
    ("observable-slow-consumer", "dotnet", "slow-first-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-slow-consumer", "dotnet", "slow-first-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-slow-consumer", "dotnet", "latest-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-slow-consumer", "dotnet", "latest-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
    ("observable-slow-consumer", "dotnet", "sentinel-frame", "correlationId"): (ZERO_CORRELATION, _NET_CORRELATION),
    ("observable-slow-consumer", "dotnet", "sentinel-frame", "paging.totalItems"): (0, _NET_LIVE_TOTAL),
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
    if field.count(".") == 1:
        parent, member = field.split(".")
        value = body.get(parent, MISSING)
        return value.get(member, MISSING) if isinstance(value, dict) else MISSING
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

    def ledger(name, *, headers=None, with_exchange=False):
        exchange = send(name, "GET", "/api/conformance/ledger", headers=headers)
        data = success(exchange)["data"]
        validate_ledger(data)
        return (data, exchange) if with_exchange else data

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

    cases.extend(exercise_presence_and_temporal(conformant))
    cases.extend(exercise_paging_and_sorting(conformant))
    cases.extend(exercise_observable(origin, exchanges, host, fired, send, ledger))

    def correlated_ledger(name, *, with_exchange=False):
        return ledger(name, headers={"X-Correlation-ID": CORRELATION}, with_exchange=with_exchange)

    cases.extend(exercise_plain_snapshot(origin, exchanges, host, fired, send, correlated_ledger))
    cases.extend(exercise_emission_guards(origin, exchanges, host, fired, send, correlated_ledger))
    cases.extend(exercise_unauthorized_subscribe(origin, exchanges, host, fired, send, correlated_ledger))
    cases.extend(exercise_slow_consumer(origin, exchanges, host, fired, send, ledger))
    if tuple(cases) != CASES:
        raise AssertionError(f"Case order drifted: {cases!r}")
    return cases


def exercise_presence_and_temporal(conformant):
    cases = []
    note = "/api/conformance/record-conformance-note"
    conformant("nullable-presence", "omitted-note", "POST", note, {"label": "absent"})
    conformant("nullable-presence", "null-note", "POST", note, {"label": "explicit-null", "note": None})
    conformant("nullable-presence", "present-note", "POST", note, {"label": "present", "note": "first note"})
    cases.append("nullable-presence")

    conformant("omitted-non-nullable", "omitted-label", "POST", note, {"note": "no label"})
    cases.append("omitted-non-nullable")

    defaulted = "/api/conformance/apply-conformance-default"
    conformant("kotlin-default", "omitted-channel", "POST", defaulted, {"label": "omitted"})
    conformant("kotlin-default", "explicit-channel", "POST", defaulted, {"label": "explicit", "channel": "priority"})
    conformant("kotlin-default", "null-channel", "POST", defaulted, {"label": "null", "channel": None})
    cases.append("kotlin-default")

    conformant("null-query-fields", "nullable-rows", "GET", "/api/conformance/nullable")
    cases.append("null-query-fields")

    slot = "/api/conformance/schedule-conformance-slot"
    for name, at, day in (
        ("offset-fraction", "2026-03-04T05:06:07.1234567+02:00", "2026-03-04"),
        ("utc-whole-second", "2026-12-31T23:59:59Z", "2026-12-31"),
        ("nanoseconds", "2026-03-04T05:06:07.123456789Z", "2026-03-04"),
    ):
        conformant("temporal-offset-wire", name, "POST", slot, {"label": name, "at": at, "day": day})
    cases.append("temporal-offset-wire")

    for name, overrides in (
        ("impossible-date", {"day": "2026-02-30"}),
        ("unparseable-instant", {"at": "not-a-time"}),
        ("offsetless-instant", {"at": "2026-03-04T05:06:07"}),
        ("iso-duration", {"length": "PT1H30M0.5S"}),
        ("constant-timespan", {"length": "01:30:00.5"}),
    ):
        payload = {"label": name, "at": "2026-03-04T05:06:07Z", "day": "2026-03-04", **overrides}
        conformant("temporal-input-rejection", name, "POST", slot, payload)
    cases.append("temporal-input-rejection")
    return cases


def exercise_paging_and_sorting(conformant):
    ranked = "/api/conformance/ranked"
    conformant("paged-sorting-get", "get-title-asc-first-page", "GET",
               ranked + "?page=0&pageSize=2&sortby=title&sortDirection=asc")
    conformant("paged-sorting-get", "get-rank-desc-last-page", "GET",
               ranked + "?page=2&pageSize=2&sortby=rank&sortDirection=desc")
    conformant("paged-sorting-get", "get-client-sort-key", "GET",
               ranked + "?page=0&pageSize=3&sortBy=rank&sortDirection=desc")

    conformant("paged-sorting-query", "query-title-desc-second-page", "QUERY", ranked,
               {"paging": {"page": 1, "pageSize": 2}, "sorting": {"field": "title", "direction": "desc"}})
    conformant("paged-sorting-query", "query-rank-asc-unpaged", "QUERY", ranked,
               {"sorting": {"field": "rank", "direction": "asc"}})

    conformant("out-of-range-page", "get-page-beyond-end", "GET",
               ranked + "?page=9&pageSize=2&sortby=title&sortDirection=asc")

    conformant("rejected-paging-sorting", "get-negative-page", "GET", ranked + "?page=-1&pageSize=2")
    conformant("rejected-paging-sorting", "get-unknown-sort-direction", "GET",
               ranked + "?sortby=title&sortDirection=sideways")
    conformant("rejected-paging-sorting", "query-unknown-sort-field", "QUERY", ranked,
               {"sorting": {"field": "missing", "direction": "asc"}})
    return ("paged-sorting-get", "paged-sorting-query", "out-of-range-page", "rejected-paging-sorting")


def read_frame(stream, name, limit=FRAME_TIMEOUT):
    """Reads one server-sent event, returning its data text and the comment/field lines that were skipped."""
    deadline = time.monotonic() + limit
    data, skipped, size = [], [], 0
    while True:
        if time.monotonic() > deadline:
            raise AssertionError(f"{name}: no frame within {limit} s")
        try:
            line = stream.readline(deadline)
        except (TimeoutError, socket.timeout):
            raise AssertionError(f"{name}: no frame within {limit} s") from None
        if line == b"":
            raise AssertionError(f"{name}: stream ended before a frame")
        size += len(line)
        if size > MAX_FRAME_BYTES:
            raise AssertionError(f"{name}: frame exceeds {MAX_FRAME_BYTES} bytes")
        text = line.decode("utf-8").rstrip("\r\n")
        if text == "":
            if data:
                return "\n".join(data), skipped
            continue
        if text.startswith(":"):
            skipped.append(text)
            continue
        field, _, value = text.partition(":")
        if field == "data":
            data.append(value[1:] if value.startswith(" ") else value)
        else:
            skipped.append(text)


def lines_until_eof(stream, name, kind, limit):
    deadline = time.monotonic() + limit
    while time.monotonic() <= deadline:
        try:
            line = stream.readline(deadline)
        except (TimeoutError, socket.timeout):
            break
        if line == b"":
            return
        yield line
    raise AssertionError(f"{name}: {kind} did not end within {limit} s")


def expect_end(stream, name, limit=FRAME_TIMEOUT):
    """Requires EOF after a terminal SSE frame, without any further data frames."""
    for line in lines_until_eof(stream, name, "stream", limit):
        if line.rstrip(b"\r\n").partition(b":")[0] == b"data":
            raise AssertionError(f"{name}: frame after the terminal frame")
    return True


def read_stream_body(stream, name, limit=FRAME_TIMEOUT):
    """Reads a non-SSE response from the same line-based transport seam."""
    content = bytearray()
    for line in lines_until_eof(stream, name, "response", limit):
        content.extend(line)
        if len(content) > MAX_FRAME_BYTES:
            raise AssertionError(f"{name}: response exceeds {MAX_FRAME_BYTES} bytes")
    return content.decode("utf-8")


def record_stream_exchange(exchanges, stream, name, path, headers, text="", body=None, **evidence):
    exchange = {"name": name, "method": "GET", "path": path, "request": None, "rawRequest": None,
                "requestHeaders": sorted(headers), "status": stream.status, "body": text, "json": body,
                "contentType": stream.headers.get("Content-Type") or "",
                "cacheControl": stream.headers.get("Cache-Control") or "", **evidence}
    exchanges.append(exchange)
    return exchange


def stream_json(name, kind, text):
    try:
        return json.loads(text)
    except ValueError:
        raise AssertionError(f"{name}: {kind} is not JSON: {text!r}") from None


def record_frame(exchanges, stream, name, path, headers, *, limit=FRAME_TIMEOUT, **evidence):
    text, skipped = read_frame(stream, name, limit=limit)
    body = stream_json(name, "frame", text)
    return record_stream_exchange(exchanges, stream, name, path, headers, text, body, skippedLines=skipped, **evidence)


def media_type(content_type):
    return content_type.split(";")[0].strip().lower()


def subscribe_fields(exchange):
    return {"status": exchange["status"], "mediaType": media_type(exchange["contentType"]),
            "cacheControl.noCache": "no-cache" in [token.strip().lower() for token in exchange["cacheControl"].split(",")]}


def observe_observable(exchange, fields):
    observed = observe(exchange, fields)
    for field in ("data", "changeSet"):
        if observed.get(field) == MISSING:
            observed[field] = None
    return observed


def is_guard_evaluation(entry):
    return (isinstance(entry, dict) and set(entry) == {"revision", "verdict"} and type(entry["revision"]) is int
            and entry["verdict"] in ("allow", "suppress", "deny"))


def validate_ledger(data):
    if not isinstance(data, dict) or set(data) - {REVISIONS_EVALUATED} != {*COUNTERS, GAUGE} or \
            any(type(data[counter]) is not int for counter in (*COUNTERS, GAUGE)):
        raise AssertionError(f"Ledger probe must return exactly the integer counters {COUNTERS!r} and {GAUGE!r}: {data!r}")
    evaluations = data.get(REVISIONS_EVALUATED)
    if not isinstance(evaluations, list) or not all(is_guard_evaluation(entry) for entry in evaluations):
        raise AssertionError(f"Ledger probe must return revision and verdict for each guard evaluation: {data!r}")


def ledger_delta(before, after):
    return {counter: after[counter] - before[counter] for counter in COUNTERS}


def poll_ledger(name, ledger, ready, limit=POLL_LIMIT):
    """Polls the ledger without triggering new observable emissions."""
    rounds = 0
    deadline = time.monotonic() + limit
    while True:
        rounds += 1
        data, exchange = ledger(f"{name}-poll-{rounds}", with_exchange=True)
        remaining = deadline - time.monotonic()
        if ready(data) or remaining <= 0:
            exchange["name"] = name
            exchange["rounds"] = rounds
            return data
        time.sleep(min(POLL_INTERVAL, remaining))


def poll_gauge(name, ledger):
    return poll_ledger(name, ledger, lambda data: data[GAUGE] == 0)


def check_gauge(case, host, name, baseline, data, fired):
    check(case, host, name, {"status": 200, GAUGE: data[GAUGE], "ledgerDelta": ledger_delta(baseline, data)}, fired)


def exercise_observable(origin, exchanges, host, fired, send, ledger):
    case = "observable-sse-lifecycle"
    path = "/api/conformance/live"
    headers = {"Accept": "text/event-stream", "X-Correlation-ID": CORRELATION}
    started = time.monotonic()
    baseline = ledger("subscribe-ledger-before")
    stream = open_stream(origin, path, headers, FRAME_TIMEOUT)
    try:
        subscribed_exchange = record_stream_exchange(exchanges, stream, "subscribe", path, headers)
        check(case, host, "subscribe", subscribe_fields(subscribed_exchange), fired)

        def frame(name):
            exchange = record_frame(exchanges, stream, name, path, headers)
            check(case, host, name, observe_observable(exchange, COMMON[(case, name)]), fired)

        frame("first-frame")
        opened = ledger("gauge-open")
        check_gauge(case, host, "gauge-open", baseline, opened, fired)

        command = "/api/conformance/set-conformance-live"
        trigger = send("trigger", "POST", command, {"revision": 1})
        check(case, host, "trigger", observe(trigger, COMMON[(case, "trigger")]), fired)
        frame("second-frame")
    finally:
        stream.close()

    closed, rounds = None, 0
    deadline = time.monotonic() + POLL_LIMIT
    while True:
        rounds += 1
        send(f"gauge-poll-{rounds}-trigger", "POST", command, {"revision": rounds + 1})
        closed = ledger(f"gauge-poll-{rounds}")
        if closed[GAUGE] == 0 or time.monotonic() > deadline:
            break
        time.sleep(POLL_INTERVAL)
    exchanges[-1]["name"] = "gauge-closed"
    exchanges[-1]["rounds"] = rounds
    check_gauge(case, host, "gauge-closed", baseline, closed, fired)
    if time.monotonic() - started > 45:
        raise AssertionError(f"{case}: exceeded its 45 s bound")
    return (case,)


def exercise_plain_snapshot(_origin, _exchanges, host, fired, send, ledger):
    case = "observable-plain-snapshot"
    path = "/api/conformance/live"
    headers = {"X-Correlation-ID": CORRELATION}
    baseline = ledger("snapshot-ledger-before")

    def verify(name, exchange, **evidence):
        observed = observe_observable(exchange, COMMON[(case, name)])
        check(case, host, name, {**observed, **evidence}, fired)

    verify("snapshot-set", send("snapshot-set", "POST", "/api/conformance/set-conformance-live", {"revision": 7}, headers=headers))
    not_ready_exchange = send("snapshot-not-ready", "GET", path, headers=headers)
    verify("snapshot-not-ready", not_ready_exchange, ledgerDelta=ledger_delta(baseline, ledger("snapshot-not-ready-ledger")))
    verify("snapshot-wait", send("snapshot-wait", "GET", path + WAIT_FOR_FIRST_RESULT, headers=headers))
    check_gauge(case, host, "snapshot-gauge", baseline, poll_gauge("snapshot-gauge", ledger), fired)
    return (case,)


def exercise_emission_guards(origin, exchanges, host, fired, send, ledger):
    case = "observable-emission-guards"
    path = "/api/conformance/guarded"
    headers = {"X-Correlation-ID": CORRELATION}
    stream_headers = {**headers, "Accept": "text/event-stream"}
    started = time.monotonic()
    baseline = ledger("guarded-ledger-before")
    stream = open_stream(origin, path, stream_headers, FRAME_TIMEOUT)
    try:
        subscribed_exchange = record_stream_exchange(exchanges, stream, "subscribe", path, stream_headers)
        check(case, host, "subscribe", subscribe_fields(subscribed_exchange), fired)

        def frame(name):
            exchange = record_frame(exchanges, stream, name, path, stream_headers)
            check(case, host, name, observe_observable(exchange, COMMON[(case, name)]), fired)

        def trigger(name, revision):
            exchange = send(name, "POST", "/api/conformance/set-conformance-guarded", {"revision": revision}, headers=headers)
            check(case, host, name, observe(exchange, COMMON[(case, name)]), fired)

        def verify_verdict(name, revision, limit=0):
            def evaluations(data):
                new_entries = data[REVISIONS_EVALUATED][len(baseline[REVISIONS_EVALUATED]):]
                return [entry for entry in new_entries if entry["revision"] == revision]

            data = poll_ledger(name, ledger, evaluations, limit)
            check(case, host, name, {REVISIONS_EVALUATED: evaluations(data)}, fired)

        frame("first-frame")
        check_gauge(case, host, "gauge-open", baseline, ledger("gauge-open"), fired)
        trigger("suppress-trigger", 1)
        verify_verdict("revision-suppressed", 1, limit=FRAME_TIMEOUT)
        trigger("allow-trigger", 2)
        frame("allowed-frame")
        verify_verdict("revision-allowed", 2)
        trigger("deny-trigger", 3)
        frame("denied-frame")
        verify_verdict("revision-denied", 3)
        ended = expect_end(stream, "stream-ended")
        record_stream_exchange(exchanges, stream, "stream-ended", path, stream_headers, ended=ended)
        check(case, host, "stream-ended", {"ended": ended}, fired)
        check_gauge(case, host, "gauge-closed", baseline, poll_gauge("gauge-closed", ledger), fired)
    finally:
        stream.close()

    exchange = send("guarded-snapshot", "GET", path + WAIT_FOR_FIRST_RESULT, headers=headers)
    check(case, host, "guarded-snapshot", observe(exchange, COMMON[(case, "guarded-snapshot")]), fired)
    if time.monotonic() - started > 45:
        raise AssertionError(f"{case}: exceeded its 45 s bound")
    return (case,)


def exercise_unauthorized_subscribe(origin, exchanges, host, fired, send, ledger):
    case = "observable-unauthorized-subscribe"
    path = "/api/conformance/secured"
    headers = {"X-Correlation-ID": CORRELATION}
    stream_headers = {**headers, "Accept": "text/event-stream"}
    baseline = ledger("secured-ledger-before")
    name = "anonymous-subscribe"
    stream = open_stream(origin, path, stream_headers, FRAME_TIMEOUT)
    try:
        response_type = media_type(stream.headers.get("Content-Type") or "")
        if response_type == "text/event-stream":
            exchange = record_frame(exchanges, stream, name, path, stream_headers, transport="sse")
            ended = expect_end(stream, name)
            exchange["ended"] = ended
        else:
            text = read_stream_body(stream, name)
            body = stream_json(name, "denial", text)
            ended = True
            exchange = record_stream_exchange(exchanges, stream, name, path, stream_headers, text, body,
                                              transport="json", ended=ended)
    finally:
        stream.close()
    after_subscribe = ledger("anonymous-subscribe-ledger")
    observed = observe(exchange, COMMON[(case, name)])
    check(case, host, name, {**observed, "mediaType": response_type, "ended": ended,
                            "ledgerDelta": ledger_delta(baseline, after_subscribe)}, fired)

    name = "anonymous-snapshot"
    exchange = send(name, "GET", path + WAIT_FOR_FIRST_RESULT, headers=headers)
    after_anonymous = ledger("anonymous-snapshot-ledger")
    observed = observe(exchange, COMMON[(case, name)])
    check(case, host, name, {**observed, "ledgerDelta": ledger_delta(after_subscribe, after_anonymous)}, fired)

    name = "authenticated-snapshot"
    exchange = send(name, "GET", path + WAIT_FOR_FIRST_RESULT, headers={**headers, **principal("conformance-user")})
    observed = observe_observable(exchange, COMMON[(case, name)])
    check(case, host, name, {**observed, "ledgerDelta": ledger_delta(after_anonymous, ledger("authenticated-snapshot-ledger"))}, fired)
    return (case,)


def exercise_slow_consumer(origin, exchanges, host, fired, send, ledger):
    case = "observable-slow-consumer"
    path = "/api/conformance/live"
    command = "/api/conformance/set-conformance-live"
    headers = {"X-Correlation-ID": CORRELATION}
    stream_headers = {**headers, "Accept": "text/event-stream"}
    started = time.monotonic()
    baseline = ledger("slow-ledger-before")

    def trigger(name, route, payload):
        exchange = send(name, "POST", route, payload, headers=headers)
        check(case, host, name, observe(exchange, COMMON[(case, name)]), fired)

    trigger("baseline-set", command, {"revision": SLOW_BASE})
    stream = open_stream(origin, path, stream_headers, FRAME_TIMEOUT)
    try:
        subscribed_exchange = record_stream_exchange(exchanges, stream, "slow-subscribe", path, stream_headers)
        check(case, host, "slow-subscribe", subscribe_fields(subscribed_exchange), fired)

        def frame(name):
            exchange = record_frame(exchanges, stream, name, path, stream_headers)
            check(case, host, name, observe_observable(exchange, COMMON[(case, name)]), fired)

        frame("slow-first-frame")
        check_gauge(case, host, "slow-gauge-open", baseline, ledger("slow-gauge-open"), fired)

        # Leave the SSE reader paused until the burst returns and the gauge is checked.
        trigger("burst", "/api/conformance/burst-conformance-live", {"from": SLOW_BASE + 1, "count": BURST})
        check_gauge(case, host, "slow-gauge-behind", baseline, ledger("slow-gauge-behind"), fired)

        revisions = []
        deadline = time.monotonic() + FRAME_TIMEOUT
        for index in range(1, BURST + 1):
            exchange = record_frame(exchanges, stream, f"burst-frame-{index}", path, stream_headers,
                                    limit=max(0.001, deadline - time.monotonic()), burstIndex=index)
            values = observe(exchange, ["data[].revision"])["data[].revision"]
            revision = values[0] if isinstance(values, list) and len(values) == 1 and type(values[0]) is int else None
            revisions.append(revision)
            if revision == BURST_LAST:
                break

        exchange["name"] = "latest-frame"
        check(case, host, "latest-frame", observe_observable(exchange, COMMON[(case, "latest-frame")]), fired)
        all_integers = all(type(value) is int for value in revisions)
        ordered = all_integers and all(left < right for left, right in zip(revisions, revisions[1:]))
        within_burst = all_integers and all(SLOW_BASE < value <= BURST_LAST for value in revisions)
        record_stream_exchange(exchanges, stream, "caught-up", path, stream_headers, deliveredRevisions=revisions)
        check(case, host, "caught-up", {"lastRevision": revisions[-1], "ordered": ordered, "withinBurst": within_burst}, fired)

        trigger("sentinel", command, {"revision": SENTINEL})
        frame("sentinel-frame")
    finally:
        stream.close()

    closed, rounds = None, 0
    deadline = time.monotonic() + POLL_LIMIT
    while True:
        rounds += 1
        send(f"slow-gauge-poll-{rounds}-trigger", "POST", command, {"revision": SENTINEL + 100 + rounds}, headers=headers)
        closed = ledger(f"slow-gauge-poll-{rounds}")
        if closed[GAUGE] == 0 or time.monotonic() > deadline:
            break
        time.sleep(POLL_INTERVAL)
    exchanges[-1]["name"] = "slow-gauge-closed"
    exchanges[-1]["rounds"] = rounds
    check_gauge(case, host, "slow-gauge-closed", baseline, closed, fired)
    if time.monotonic() - started > 45:
        raise AssertionError(f"{case}: exceeded its 45 s bound")
    return (case,)
