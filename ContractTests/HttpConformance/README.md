# Selected cross-runtime HTTP conformance

An explicit HTTP test runs three real hosts in separate processes:

- A repository-authored ASP.NET Core task board against published `Cratis.Arc` **22.14.0**.
- The real KSP-generated Kotlin Spring Boot task-board sample.
- The real KSP-generated ordinary-Java Spring Boot task-board sample.

The .NET fixture uses public Arc startup and model-bound discovery, not handwritten endpoint/envelope
substitutes. It has an in-memory task store and no Chronicle, MongoDB or external database. Its binaries
come only from NuGet. Nothing is read or built from the sibling Arc checkout. JVM samples consume the
local framework source and their existing public starter/configuration.

## Explicit run

Install JDK 17 and .NET SDK **10.0.400**, with both Microsoft.NETCore.App and Microsoft.AspNetCore.App
**10.0.11**. The SDK/source configuration is shared with the proxy-capture harness; the HTTP Web project
has its **own** 71-package lock and archive checksums because framework-provided dependencies are pruned.
Normal runs use locked restore and verify exact graph membership, package archives and cached payloads.
Changing these pins requires a separate reviewed restore, not a silent update in a test run.

From the physical repository root, with `JAVA_HOME`/`PATH` set:

```bash
ai-work-lifecycle --repo "$PWD" run-task paired-http -- sh -c \
  './gradlew :ContractTests:httpConformanceTest --no-configuration-cache \
    -Parc.httpConformance.output="$AI_WORK_KEEP/http-proof"'
```

Choose a new task name for each run. The task builds the two sample boot JARs, runs the Python harness
unit tests, restores/publishes the pinned .NET fixture, then executes the hosts sequentially. It is
**not attached to ordinary `check`, `build`, proxy capture or TypeScript generation**. Explicit runs
require Python 3.9+, the pinned runtimes and NuGet access/cache; missing prerequisites fail, not skip.

The runner verifies .NET's published runtime configuration and readiness-reported loaded framework
locations, checks Java 17, and records executable/sample-JAR/input hashes. Archive hashes are integrity
pins, not independent publisher authentication or execution attestation.

## Nine shared cases

Each host must pass every case; a combined result is published only after all three finish:

1. A fresh host returns an empty query array.
2. Two create commands return distinct UUID identifiers and exact typed title responses.
3. GET by identifier returns the requested one of two distinguishable tasks.
4. RFC QUERY by identifier returns the requested task, with `Cache-Control: no-store`.
5. Enumerable QUERY returns the complete two-task snapshot.
6. Successful command validation returns no handler response and leaves the complete snapshot unchanged.
7. Completion returns the exact updated task and changes only that task in the subsequent snapshot.
8. Malformed command JSON returns 400 with `malformedRequest` validation, no parser exception/stack,
   and leaves the complete snapshot unchanged.
9. An unknown route returns 404.

Successful command/query envelopes must report success/authorized/valid, no exceptions or validation
failures, and a valid correlation UUID. Boolean and numeric values are not interchangeable. Snapshots
are compared as complete task objects keyed by identifier: incidental array order is not asserted.
Raw response bodies, methods, paths, request fixtures, statuses and selected response headers are retained
unchanged in `results.json`, including fields outside the shared assertions.

## Conformance cases and recorded divergences

Cases 10–29 use corresponding types on each host: .NET in the `HttpConformance.Conformance`
namespace of `DotNet/Program.cs`, and Kotlin and Java in each sample's `conformance` package. All three
route to `/api/conformance/...`. A `ConformanceLedger` counts handler executions. The harness reads the
anonymous `/api/conformance/ledger` probe to distinguish rejection from execution and count live
subscriptions. The suite has 29 cases per host; [Proxy Contract CI run 50590170765](https://github.com/Cratis/Arc.Kotlin/actions/runs/50590170765)
passed all 29 cases on each host.

The ranked query serves GET and QUERY at `/api/conformance/ranked`. It returns a `List` on the JVM
and an `IQueryable` on .NET. In each JVM sample, query method names must be distinct within the
`conformance` package: the TypeScript proxy filename comes from the method name. `rankedRows` avoids
colliding with the nullable query's `Rows.ts` even though the HTTP routes already differ.

| Case | Requests | Common contract |
| --- | --- | --- |
| custom-command-validation | validate route, empty name | 400, one error: severity 3, `A name is required.`, members `["name"]`, reason `rule`; no handler |
| validation-rejection | execute empty name; execute named | rejected as above; then 200 and one registration |
| anonymous-denial | `[Authorize]` command without, then with, a client principal | 403 `isAuthorized: false`, no handler; then 200 |
| authorized-denial | `Roles = conformance-admin` command, wrong role then right role | 403, no handler; then 200 |
| malformed-query-conversion | GET `value=not-a-number`; QUERY with non-numeric paging | 400 `malformedRequest`, no handler |
| nullable-presence | Record a note with `note` omitted, `null`, or populated | 200 and one execution each; the label is echoed. The first two omit `response.note`; the third echoes it. |
| omitted-non-nullable | Record a note without `label` | 200 and one execution; the note is echoed and `response.label` is absent. |
| kotlin-default | Apply a default with `channel` omitted, `"priority"`, or `null` | 200 and one execution each, with the label echoed. Only the supplied `"priority"` appears as `response.channel`. |
| null-query-fields | GET `/api/conformance/nullable` | 200, unchanged ledger. `full` has `note: "present"`, `count: 2`, and `day: "2026-03-04"`; `sparse` follows and omits those three fields. |
| temporal-offset-wire | Schedule slots with a nonzero offset, a whole-second UTC value, and a nine-digit UTC fraction; omit `length` | 200 and one execution each. The echoed `at` values are `2026-03-04T03:06:07.1234567Z`, `2026-12-31T23:59:59Z`, and `2026-03-04T05:06:07.123456789Z`. The label and date are echoed; `length` is absent. |
| temporal-input-rejection | Schedule slots with `2026-02-30`, an unparseable or offsetless instant, ISO duration `PT1H30M0.5S`, or constant-format `01:30:00.5` | Only the ISO duration succeeds: 200, one execution, and the same duration in `response.length`. The other requests return 400 `malformedRequest` without execution. |
| paged-sorting-get | GET with `sortby`: title ascending, page 0 of size 2; rank descending, page 2 of size 2. Then GET with `sortBy`: rank descending, page 0 of size 3 | 200 and one execution each. Row IDs in order: `a,b`; `b`; `c,e,a`. All report 5 total items and respectively 3, 3, and 2 total pages. |
| paged-sorting-query | QUERY ranked rows: title descending, page 1 of size 2; then rank ascending without paging | 200 and one execution each. The paged request returns `c,b` with 5 total items and 3 total pages. The unpaged request returns `b,d,a,e,c` with 5 total items and 0 total pages. |
| out-of-range-page | GET ranked rows by ascending title, page 9 of size 2 | 200, an empty array, 5 total items, 3 total pages, and one execution. |
| rejected-paging-sorting | GET page −1 with size 2; GET with `sortDirection=sideways`; QUERY sorting by `missing` | Both GETs return 400 `malformedRequest` without execution. The unknown field returns 500 with a redacted exception and no rows after one execution. |
| observable-sse-lifecycle | Direct GET `/api/conformance/live` with `Accept: text/event-stream` and a request correlation id; `SetConformanceLive` with revision 1; client close | 200 `text/event-stream` with `no-cache` among the cache directives. First frame: one row `live` with revision 0, success flags, the request correlation id and 1 total item. The command (200, one execution) pushes a second frame with revision 1. A `live` gauge on the ledger probe is 1 while the stream is open and returns to 0 after the client closes. |
| observable-plain-snapshot | Set `live` to revision 7; plain GET `/api/conformance/live` with and without `waitForFirstResult=true` | Without waiting: 202, `isReady: false`, authorized, no exceptions. With waiting: 200 with the `live` row at revision 7, success flags, the request correlation id and 1 total item. The live-subscription gauge returns to 0. |
| observable-emission-guards | Direct GET SSE `/api/conformance/guarded`; publish revision 1; publish revision 2 only after the ledger records revision 1 as suppressed; publish revision 3; then plain GET with `waitForFirstResult=true` | SSE delivers revisions 0 and 2 but suppresses 1. The ledger probe's `revisionsEvaluated` records revision 2 as allowed and revision 3 as denied. Revision 3 produces a terminal unauthorized frame and EOF, and the live-subscription gauge returns to 0. The plain snapshot returns 403 unauthorized with no revision. |
| observable-unauthorized-subscribe | Anonymous GET SSE and plain GET `/api/conformance/secured`; repeat the plain GET with a principal and `waitForFirstResult=true` | Anonymous SSE opens with 200, sends one unauthorized frame with the request correlation id, then ends. The plain anonymous GET is 403. Neither executes the query. The authenticated snapshot is 200 with `secured` at revision 0, the request correlation id and 1 total item, after one execution. |
| observable-slow-consumer | Set live to 1000, GET SSE `/api/conformance/live`, read one frame, POST one 24-revision burst without reading, then catch up and send a sentinel | Gauge 1 while behind; delivered revisions strictly increase within 1001–1024 and end with 1024; the next frame is the sentinel 1025; gauge 0 after close. The delivered count is evidence only, because JVM sources conflate. |

For ranked pages, the projection checks every returned row's `id`, `title`, and `rank` in order,
plus `paging.page`, `paging.size`, `paging.totalItems`, and `paging.totalPages`.

The principal uses the `x-ms-client-principal`, `-id` and `-name` headers, which the .NET
Microsoft Identity Platform handler and the JVM sample principal factories all read. The JVM
samples run with `--cratis.arc.samples.default-identity=false`, because otherwise a missing
principal becomes a privileged sample user. .NET uses Arc's own `Cratis.Arc.Authorization.AuthorizeAttribute`
and calls `UseAuthentication` without `UseAuthorization`. Arc's filter decides, as it does on the JVM.

Each request is compared through a declared projection of the **raw response text**. The projection
covers selected status, envelope, validation, echo and query fields, plus the ledger delta. An absent
member is distinct from JSON `null`. A host may differ from the common contract only through an
`EXPECTED_DIVERGENCES` entry `(case, host, request, field) -> (observed value, reason)`, where the reason
cites a pinned source line. An unlisted difference fails the run. So does a listed one whose value
changed, one that now matches the common contract (stale), or a declared entry that never fired.
Neither side is normalised.

- **Malformed query conversion (.NET):** Arc 22.14.0 converts the unparseable GET `int` to `0` and runs
  the query (200, echo counted). For QUERY, the paging `JsonException` becomes a redacted error result
  instead of malformed-request validation. The status is 400 on all three hosts for that request.
- **Omitted non-nullable label (Kotlin):** The command returns 400 `malformedRequest` with no echo or
  handler execution. Java and .NET execute and omit `response.label`.
- **Kotlin default (Kotlin):** Omitting `channel` echoes `"standard"`. Sending `channel: null` returns
  400 `malformedRequest` with no echo or handler execution. Java and .NET execute both requests and
  omit `response.channel`.
- **Temporal offset and precision (.NET):** `response.at` keeps `2026-03-04T05:06:07.1234567+02:00` for
  the nonzero offset, emits `2026-12-31T23:59:59+00:00` for whole-second UTC, and returns
  `2026-03-04T05:06:07.1234567+00:00` for the nine-digit input. Kotlin and Java return the `Z` values
  shown above and preserve all nine fractional digits in that input.
- **Temporal input rejection (.NET):** With the fixture's `TZ=UTC`, the offsetless instant succeeds
  and echoes `2026-03-04T05:06:07+00:00`. The ISO duration returns 400 `malformedRequest` without
  execution. The constant-format `TimeSpan` succeeds and echoes `01:30:00.5000000`. Both successful
  requests execute the slot handler once.
- **GET sort-key casing (.NET):** With `sortBy=rank`, .NET ignores the sort and returns `d,a,e` on
  the tested first page. Kotlin and Java accept `sortBy` as well as `sortby` and return `c,e,a` for
  that request.
- **Unpaged sorted QUERY total (.NET):** All three hosts return `b,d,a,e,c`, but .NET reports
  `paging.totalItems: 0` rather than 5.
- **Negative GET page (.NET):** All three hosts return 400 without executing the query. .NET reports
  reason `rule` with `Page number must be greater than or equal to 0`; Kotlin and Java report
  `malformedRequest`.
- **Unknown GET sort direction (.NET):** `sortDirection=sideways` is accepted as ascending. The query
  executes once and returns `a,b,c,d,e` with all paging values zero. Kotlin and Java reject it before
  execution.
- **Successful SSE frame correlation id (.NET):** successful frames carry the all-zero correlation id. Kotlin and
  Java echo the request's id. In .NET 22.14.0 `ClientObservableSSE.cs:44` creates a bare `QueryResult`.
- **Observable frame total (.NET):** each one-row frame reports `paging.totalItems: 0`, because
  `ClientObservableSSE.cs:85` never sets a total for a subject emission. Kotlin and Java report 1, the
  emitted row count.
- **Observable snapshot totals (.NET):** `snapshot-wait` and `authenticated-snapshot` report
  `paging.totalItems: 0` because `ObservableQueryHttp.cs:150-160` uses the subject context's unset total.
  Kotlin and Java report 1.
- **Model-bound observable context (.NET):** in Arc 22.14.0, the async query pipeline's context does not
  flow back to `QueryEndpointMapper.cs:136-141`. The plain and authenticated successful snapshots and
  the terminal guard-denial frame carry the all-zero correlation id (`ObservableQueryHttp.cs:150-153`,
  `ClientObservableSSE.cs:158`). Model-bound SSE guards see the name `[NotSet]` and empty arguments
  (`ClientObservableSSE.cs:137-144`), so the fixture scopes its guard to emissions from the guarded source.
  The missing context was fixed in Arc 22.23.0.
- **Guarded snapshot (.NET):** the SSE path consults emission guards, but the plain HTTP snapshot path
  in `ObservableQueryHandler.cs:155-162` does not. The guarded snapshot returns 200 success with revision 3
  on .NET, not the 403 unauthorized result on Kotlin or Java.
- **Anonymous subscribe (.NET):** `QueryEndpointMapper.cs:129-149` authorizes before selecting the SSE
  transport, so the response is 403 `application/json` rather than 200 with an unauthorized SSE frame.
  The pipeline denial carries the request correlation id on all three hosts.

The standard-library SSE reader skips comment and non-`data` lines (Java sends a `: ping` comment),
joins multi-line `data` fields, and fails with the exchange name after a 10-second frame wait or a
frame over 1 MB. In the lifecycle case, after the client closes, the harness sends a command and reads
the gauge, up to 20 seconds, then fails if it is not 0. The rounds needed are recorded, not compared:
.NET reached 0 after one round in the passing run, Kotlin and Java after two. The successful streams'
`Content-Type` and `Cache-Control` spelling differ by host (.NET `text/event-stream; charset=utf-8` and
`no-cache`; JVM `text/event-stream;charset=UTF-8` and `no-cache, no-store`), so only the media type and
the `no-cache` directive are compared.

## Deliberate limits

This is a selected task-board wire contract, **not full Arc API parity**. The Kotlin sample's creation
also returns a server-handled value; JVM completion uses the provide/revision lifecycle whereas the
.NET fixture performs a synchronous in-memory update. The suite proves the common HTTP result, not
those internal lifecycle mechanisms or concurrent access. Successful validate-route nonexecution is
not equivalent validation-rule discovery or rejection-policy coverage.

Do not conflate these observed differences with equality:

- The original task-board snapshots do not compare paging totals: the Kotlin list counts rows, but
  the Java array and .NET plain enumerable do not. The ranked fixture checks ordered rows and paging
  metadata for the GET and QUERY requests above.
- Framework-generated 404 bodies differ. Only their HTTP status is asserted.
- Correlation IDs, task IDs, framework headers, JSON property order and local ports are not expected to
  be byte-identical. Relationships and relevant field contracts are asserted without rewriting bodies.

Authentication schemes beyond the client-principal headers, validation-rule discovery, the WebSocket
transport, database behavior, cross-store atomicity and outbound overflow under real TCP backpressure
are outside this slice. The package pin, not any local .NET source checkout, identifies the executed
binaries.

## Process and output safety

- Hosts bind loopback using OS-assigned ports. HTTP requests ignore ambient proxies and reject redirects.
- JVM configuration comes from the packaged application properties and an allowlisted environment, not
  `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, or external Spring configuration environment variables.
- A child has a 90-second startup bound and 180-second whole-lifetime bound, including HTTP exchanges.
  Output is drained continuously to a maximum 4 MB log. Each response is limited to 1 MB, with a 20-second
  socket timeout; the whole-child deadline also bounds slowly streamed responses.
- Normal failure, cancellation/SIGTERM and success terminate and join the owned child and its supervisor
  threads. An unresponsive child is killed. SIGKILL of the runner itself cannot guarantee cleanup.
- Evidence must target a nonexistent path in the current task's `.ai-work` keep/output area. Existing or
  symlink destinations are refused. Final publication is atomic without replacement; failed attempts
  retain logs and exchanges in task-owned scratch and never publish a success result.
- Lifecycle may retain protected source/package scratch; do not bypass its cleanup refusals. No automatic
  deletion of existing captures, worktrees, user databases or historical artifacts occurs.

Harness tests run without framework hosts:

```bash
ai-work-lifecycle --repo "$PWD" run-task paired-http-harness -- \
  python3 -B -m unittest discover -s ContractTests/HttpConformance -v
```

They exercise fixture mutation rejection, two-ID query selection, exact no-side-effect snapshots,
loopback/proxy/redirect policy, runtime/readiness errors, timeouts, log bounds, SIGTERM and child cleanup.
They supplement—but never replace—the real three-host gate.
