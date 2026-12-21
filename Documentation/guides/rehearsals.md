---
title: Rehearsals
description: Declare stages inside the production deployment, let authorized callers run their requests in one, give each its own configuration, and audit every switch.
---

A rehearsal is a stage inside the production deployment: the same code and the same host, where an authorized caller can try something out before everyone gets it. A request runs in at most one rehearsal, and a request that names none runs in production. Arc refuses a request that asks for a rehearsal it may not run in with 403; it never runs it in production instead.

## Declare a rehearsal

Declare each rehearsal as a `RehearsalDefinition` bean. Its preset grants audiences to every request that runs in it and suspends parts for them, on top of what the caller really holds.

```kotlin
@Configuration
class Rehearsals {
    @Bean
    fun staging() = rehearsal("Staging") {
        description("Against partners' test systems")
        grants("Preview")
        suspends("Payments/Settlement")
        chronicle { it.allowMerge() }
    }
}
```

```java
@Bean
RehearsalDefinition staging() {
    return RehearsalBuilder.rehearsal("Staging")
        .description("Against partners' test systems")
        .grants("Preview")
        .suspends("Payments/Settlement")
        .build();
}
```

A name starts with a letter, holds letters, digits and dashes, is at most 32 characters long, and is not `Production` or `Main` in any casing. Names are unique without regard to case: two rehearsals with the same name fail startup. Merging into production is off unless `chronicle { it.allowMerge() }` says otherwise.

## Decide who may select a rehearsal

Selecting a rehearsal is gated the way commands and queries are: availability first ("is it there for you"), then authorization ("are you allowed"). Both are declared on the rehearsal:

```kotlin
@Bean
fun staging() = rehearsal("Staging") {
    availableFor("Rehearsers")
    authorize("RehearsalUsers")
    allowsOverrides(AvailabilityOverridePermission.Narrow) { it.availableFor("Testers").authorize("RehearsalUsers") }
}
```

```java
RehearsalBuilder.rehearsal("Staging")
    .availableFor("Rehearsers")
    .authorize("RehearsalUsers")
    .allowsOverrides(AvailabilityOverridePermission.Narrow, overrides -> overrides.availableFor("Testers").authorize("RehearsalUsers"))
    .build();
```

| Builder | Meaning |
| --- | --- |
| `availableFor(audiences...)` | Callers holding any of the audiences may select it. |
| `available(expression)` | Callers for whom an `AvailabilityExpression` holds may select it: audiences, exclusions, blocks and conditions, as on parts. |
| `authorize(policy)` | Callers must satisfy the named Arc `AuthorizationPolicy` (a bean, keyed by its bean name). |
| `allowsOverrides(permission) { ... }` | Callers who pass the gates inside the block may override availability in the rehearsal, as far as `narrow` or `widen` allows. |

Every availability gate must hold, then the policy. The audiences are evaluated as in production: tenant, user and system grants only, never the rehearsal's own preset or rehearsal-level grants, so a rehearsal cannot grant access to itself. Availability gates need the application's [availability](availability.md); without it a rehearsal that declares them is available to nobody. A rehearsal that declares neither `available...` nor `authorize` cannot be selected by anyone outside Development; one that declares only one is decided by that one, and always needs an authenticated caller.

A refusal tells who can help: `not-available` means the operator can grant the audiences, `forbidden` means the caller does not satisfy the policy and only the application owner can change that.

## Choose a rehearsal per request

A client names the rehearsal in the `x-cratis-rehearsal` header. Whether Arc accepts it depends on how the host is reached:

| Host | What Arc trusts |
| --- | --- |
| Behind AuthProxy | Only what an `ArcRehearsalProofVerifier` proves AuthProxy wrote: the rehearsal, the overrides and the override permission. A rehearsal header without the proof is refused. |
| Development | The headers as sent, from any caller, with the `widen` override permission. |
| Anywhere else | The application lock `cratis.arc.switching.allow-rehearsal-switching`, then the rehearsal's gates through the `SwitchingPolicy`. |

Open the application lock:

```yaml
cratis:
  arc:
    switching:
      allow-rehearsal-switching: true
```

The default `DefaultSwitchingPolicy` decides from what each rehearsal declares. Register your own `SwitchingPolicy` bean to decide differently; from Java, implement `AsyncSwitchingPolicy` and register it wrapped in `AsyncSwitchingPolicyAdapter`.

A refused request is answered with `403` and a JSON body naming the refusal:

| `refusal` | Why |
| --- | --- |
| `not-available` | The rehearsal is not available to the caller. |
| `forbidden` | The caller does not satisfy the rehearsal's policy, is anonymous, or the rehearsal declares no access. |
| `switching-not-allowed` | The application lock is closed. |
| `undeclared` | The application does not declare the rehearsal, the name is not valid, or the header was sent twice. |
| `not-proven` | Behind AuthProxy, the rehearsal is not covered by its proof. |

The `x-cratis-branch` header is never read.

### Deprecated switching settings

The settings `cratis.arc.switching.rehearsal-roles`, `override-permission` and `override-roles` are deprecated: declare who may select a rehearsal, and who may override availability inside it, on the rehearsal. They are still accepted:

- `rehearsal-roles` (a comma-separated string or a list) only narrows. Arc trims entries, drops blanks, and rejects the reserved names `*` and `**` at startup. Outside Development, a caller who passes the application lock and the rehearsal's gates must also hold one of the roles, or is refused as `forbidden`, and `GET /.cratis/rehearsals/selectable` and `/.cratis/me` leave the rehearsal out. The roles never open a rehearsal the gates refuse. Omit the setting or leave it empty to add no role requirement. A request under an AuthProxy proof is not checked again: AuthProxy confirmed the selection through `GET /.cratis/rehearsals/selectable`. Arc asks the servlet container whether the caller holds the roles (`isUserInRole`) apart from the caller's identity, and uses the answer for this check only: the rehearsal's gates, its override gates and the tenant are decided on the identity as it is without the setting.
- `override-permission` and `override-roles` grant nothing. When `override-permission` is not `none` or `override-roles` holds a role, Arc logs one warning at startup; a permission it cannot read is reported, never fatal.

Availability overrides outside Development apply only inside a rehearsal that declares `allowsOverrides`, for callers who pass its override gates; production always runs as declared, and overrides sent there are dropped.

A host counts as behind AuthProxy when `cratis.arc.forwarded-identity.enabled` or `cratis.arc.platform-identity.enabled` is on, or an `ArcRehearsalProofVerifier` bean is registered. With [signed forwarded identity](security.mdx#verify-the-authproxy-signed-forwarded-identity) on, Arc verifies the AuthProxy proof itself and trusts a rehearsal only under a v3 proof. Without a verifier, such a host refuses every rehearsal header and drops every override. [Signed forwarded identity v2](security.mdx#verify-the-signed-forwarded-identity-v2) does not cover the rehearsal, so a host with only v2 on is not behind AuthProxy here, and a rehearsal header is decided by the switching policy, as on Arc for .NET.

Clients without a browser never send the rehearsal selection header (`x-cratis-rehearsal`). AuthProxy selects their rehearsal: from a rehearsal claim in the token (an identity provider app role or scope such as `rehearsal:Staging`) for delegated clients such as an MCP server, otherwise from its client registration mapping (`client_id` to rehearsal) for machine clients, otherwise production. It forwards the selection in `x-cratis-rehearsal` under the v3 proof, which Arc trusts like a browser's selection. Personal access tokens are issued for one rehearsal, and an on-behalf session runs in the rehearsal it is pinned to.

The rehearsal follows the request into its handler, its query and its observable query, and every coroutine they start. Read it with `currentRehearsal()`, and run work the application starts itself in a rehearsal, such as handling an event of it, with `withRehearsal(context) { ... }`.

### Expecting a rehearsal

A client can send `x-cratis-expected-rehearsal` with the rehearsal name it expects to run in, or `production`. Arc checks the expectation after resolving and allowing the rehearsal, before auditing the request or running a handler. If the expectation does not match, Arc responds with `409 Conflict`, `Cache-Control: no-store`, and the effective rehearsal. This keeps a page loaded in one rehearsal from writing into another after a switch:

```json
{"refusal": "rehearsal-mismatch", "effective": "production"}
```

Arc ignores case and surrounding whitespace. Without the header, the request makes no claim and runs as before. An empty value or a repeated header is a mismatch. This header never selects a rehearsal; `x-cratis-rehearsal` does. A refused rehearsal still gets its `403` first. Arc also rejects a mismatch on a WebSocket or Server-Sent Events request before the socket upgrades or the stream opens.

## Give a rehearsal its own configuration

Production keys stay as they are. A rehearsal's value lives under `rehearsals.<Name>`, and every key a rehearsal does not set falls back to production:

```yaml
partner-api:
  base-url: https://api.partner.com
  timeout: 30s
rehearsals:
  Staging:
    partner-api:
      base-url: https://sandbox.partner.com
```

`RehearsalConfiguration` binds a section once for production and once for each rehearsal, and creates one service per rehearsal from the section as that rehearsal sees it:

```kotlin
@Bean
fun partnerApi(configuration: RehearsalConfiguration) = configuration.options("partner-api", PartnerApi::class.java)

@Bean
fun partnerClients(configuration: RehearsalConfiguration) =
    configuration.instances("PartnerClient", "partner-api") { section -> PartnerClient(section.value("base-url")) }
```

Inside a request, `partnerApi.current()` and `partnerClients.current()` answer for the rehearsal it runs in. Instances that are `AutoCloseable` are closed with the application. Once started, Arc logs each registered integration that has no configuration of its own in a rehearsal and uses production's; that is information, not an error.

## Override availability for one request

A caller with an override permission inside its rehearsal (`widen` for everyone on a Development host) can switch [availability](availability.md) audiences and parts for its own requests in `x-cratis-availability-overrides`. `narrow` switches off only; `widen` switches on and off. Overrides apply on top of the gates, the real grants and the rehearsal preset, and are never stored. A suspension, real or from the preset, is never overridable.

The value is `v1.<manifestVersion>.<bits>`: two bits per entry (`00` none, `01` on, `10` off), packed least significant bit first, in base64url without padding. The entries are the declared audiences prefixed `audience:`, then every module, feature and slice path prefixed `part:`, each sorted ordinal; the version is the first 16 hexadecimal characters of the SHA-256 of the entries joined by line feeds. Build it with `AvailabilityOverrideEncoding.encode(availabilityService.overrideManifest, switches)`. Overrides encoded against another manifest, with the reserved value `11`, or malformed, are dropped and logged; they never fail the request.

`GET /.cratis/availability/model` answers the declared audiences, the entries with their `manifestVersion`, and the overrides of the request as far as the caller may apply them.

## What clients can discover

| Route | Answers |
| --- | --- |
| `GET /.cratis/me` | The identity, plus `rehearsal` (the current one or `null`) and `switching`: `tenant`, `rehearsal` and `user` as `selectable`, `fixed` or `not-allowed`, and `overrides` as the permission the request runs with (`none` in production outside Development). |
| `GET /.cratis/rehearsals` | The declared rehearsals with `name`, `description`, `grants`, `suspends` and `access` for the caller: `selectable`, `not-available` or `forbidden`. Open in Development, authenticated elsewhere. |
| `GET /.cratis/rehearsals/selectable?purpose=select\|revalidate&rehearsal=<Name>` | `{ "rehearsals": [...], "overridePermission": "none\|narrow\|widen", "refusal": ... }` for the caller: the selectable rehearsals, the permission inside the one asked for, and why that one is refused when it is. AuthProxy calls it to confirm a selection. It needs an authenticated caller and is mapped only when rehearsal switching is allowed. |

`/.cratis/me` adds `rehearsal` and `switching` only when an identity details provider is registered, because the route exists only then.

## Audit who switched

Arc records each confirmed or refused selection, each refused revalidation, each request refused for its rehearsal (as a refused selection, for an authenticated caller naming a valid rehearsal), each request a Development host or the switching policy let into a rehearsal, and each use of overrides. A refusal carries why, in its wire form. The default `Audit` writes an information entry to the `audit` logging category with a stable `eventId` (9100 to 9107) and the subject, tenant, rehearsal, refusal and detail as key-value pairs; the span event carries the refusal as `cratis.audit.refusal`. With the [observability starter](observability.md) and the OpenTelemetry API on the classpath, each record is also a `cratis.audit` event on the current span, and every request span carries `cratis.tenant`, `cratis.rehearsal` and `cratis.selection.elevated`.

With `io.cratis:arc-chronicle-spring-boot-starter`, each record is also appended to the production event log of its tenant as an event of the same name (`RehearsalSelectionRefused`, `NonDefaultContextAccepted`, ...) carrying the tenant, rehearsal, detail and refusal, keyed by the subject (`anonymous` without one), as Arc on .NET appends them. Audit events always go to production, so merging or deleting a rehearsal cannot lose them.

Register your own `Audit` bean to send records elsewhere. Only a valid rehearsal name is recorded, and a failure to record is logged and never fails the request.

## Work in a rehearsal with Chronicle

With `io.cratis:arc-chronicle-spring-boot-starter`, a rehearsal is a Chronicle rehearsal of the tenant's namespace, through the Chronicle.Kotlin rehearsal API:

- **Appending.** A command running in a rehearsal appends its events to the rehearsal's event store, `{namespace}~{rehearsal}`, never to production. Read models it resolves by command key, and compliance releases of the query's read models, come from the rehearsal's event store too.
- **Registration.** Each rehearsal is registered in the namespace before it is first used, with its merge setting: `chronicle { it.allowMerge() }` lets the rehearsal be merged into production. A failed registration is logged and tried again on the next use; Chronicle registers a rehearsal on its first append anyway, with merging off.
- **Events.** Chronicle records the rehearsal on each event; `EventContext.rehearsal` names it.
- **Reactors and reducers.** Every reactor and reducer delivery runs in the rehearsal of the namespace its events come from: `RehearsalObserverDeliveryScope` installs it for each handler, batch method and fold, so `currentRehearsal()`, `RehearsalOptions.current()` and `RehearsalInstances.current()` resolve the rehearsal, and Arc commands a reactor executes append to the rehearsal's event store. Deliveries of production, and of branches of production, run in production. The Chronicle starter registers the scope with the client; an application that builds its own `ChronicleOptions` passes the bean to `withObserverDeliveryScopes`. `RehearsalReactors.runIn(eventContext) { ... }` remains for work the application starts outside a delivery.
- **Read models.** Chronicle projects a rehearsal's events into read models suffixed `~{rehearsal}` in the namespace's read-model database and overlays them on production. Arc reads Chronicle read models through Chronicle, which serves the overlay; read models the application reads itself go through a [read model overlay](#read-models-in-a-rehearsal-or-branch).

## Read models in a rehearsal or branch

A query running in a rehearsal reads the rehearsal's read models on top of production's: an instance the rehearsal has is read from the rehearsal, one it removed is hidden, and the rest is read from production. The overlay of the current work is `ReadModelOverlays.current()`: the one entered, otherwise that of the rehearsal the work runs in, otherwise production. Writes always go to production's collections and tables; Chronicle writes the read models of a rehearsal or branch itself.

Chronicle keeps the read models of a rehearsal or branch next to production's, named `{name}~{suffix}`: the suffix of a rehearsal is its lowercased name, that of a branch ten characters of lowercase base32 derived from its identifier, and a branch of a rehearsal combines both, `{rehearsal}~{branch}`. What a rehearsal or branch removed is kept with its event store data, never with the read models:

| Layer | Tombstones (MongoDB) | Tombstones (SQL) |
| --- | --- | --- |
| A rehearsal | `branch-tombstones` in `{event store}+es+{namespace}~{rehearsal}` | `BranchTombstones` in the rehearsal's database, `{database}+es+{event store}+{namespace}~{rehearsal}` |
| A branch of production | `branch-tombstones~{branch}` in `{event store}+es+{namespace}` | `BranchTombstones~{branch}` in `{database}+es+{event store}+{namespace}` |
| A branch of a rehearsal | `branch-tombstones~{branch}` in the rehearsal's database | `BranchTombstones~{branch}` in the rehearsal's database |

**Spring Data MongoDB.** `io.cratis:arc-spring-data-mongodb` wraps every `MongoDatabaseFactory` bean, so templates and repositories read through the overlay: finds, counts, distinct values and aggregations run as one aggregation that unions the layers, keeps the nearest version of each document and hides what a layer removed, and only then applies the query's filter, sort, skip and limit, so paging and counts are those of the overlaid collection. Change streams watch the collections of every layer. Tombstones are read from the event store databases on the same client with `ChronicleMongoReadModelTombstones`; declare a `MongoReadModelTombstones` bean to read them elsewhere, or a bean named `arcMongoReadModelOverlays` to replace the wrapping. Wrap a factory or database the application creates itself with `MongoReadModelOverlays.wrap(...)`. A change stream does not watch the tombstones, and index hints are left out of overlaid reads.

**Spring Data JPA.** `io.cratis:arc-spring-data-jpa` registers `ReadModelOverlayStatementInspector` as Hibernate's statement inspector (after one the application configures as an instance). Outside production, every table a query reads from is replaced by a derived table that reads each existing layer with `UNION ALL`, nearest first, hides a row a nearer layer has or removed, and reads production at a branch's fork point; the query's filter, sort, paging and counts apply to the overlaid rows. Composite keys are matched on Chronicle's canonical encoding in the `__compositeKey` column. Long names are clipped the way Chronicle clips them. No tombstones are read until you declare where they are, for instance for Chronicle on PostgreSQL:

```kotlin
@Bean
fun tombstones(): JpaReadModelTombstones =
    ChronicleJpaReadModelTombstones.postgreSql(serverUrl, "chronicle", "Shop", username, password)
```

A table without a primary key is read from production. Lookups that fail make the query fail rather than read production.

## Branches

A branch is a short-lived copy of production or of a rehearsal that work can run in, such as a simulation, and that Chronicle later merges or discards. With the Chronicle starter, inject `RehearsalBranches` (also an `IBranches`) to start, get and enter branches of the current tenant's production namespace:

```kotlin
val lease = BranchLease(Duration.ofHours(4), Duration.ofDays(1))
val branch = branches.start(BranchName("Simulation"), BranchId(simulationId), lease, listOf("pricing"))
val prices = branches.runIn(branch) {
    commands.execute(ChangePrice(productId, price), options)
    priceRepository.findAll()
}
branch.renew()
branch.discard()
```

- **Identifier, lease and tags.** The application supplies the branch's identifier, its lease (how long it lives and how long an expired branch stays readable) and its tags. `get`, `getOpen`, and the branch's `renew`, `discard` and `merge` go to Chronicle, which allows merging only where it allows it.
- **Origin.** A branch started while the work runs in a rehearsal is a branch of that rehearsal; otherwise it is a branch of production. A branch is never started from work running in a branch: `BranchCannotStartInABranch`.
- **Never selected by a caller.** A branch is entered only by the application, with `runIn` (coroutines) or `callIn` (blocking Java work); the `x-cratis-branch` header is ignored.
- **Work in a branch.** Arc commands it executes append to the branch's event store, read models it resolves by command key come from the branch, it resolves the configuration of the rehearsal the branch was started from, and its queries read the branch's read models: a branch of production over production as it was at the fork point, a branch of a rehearsal over the live rehearsal. To only read a branch, enter `withReadModelOverlay(branch.readModelOverlay()) { ... }`.
