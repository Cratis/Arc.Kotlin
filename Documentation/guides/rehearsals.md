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

## Choose a rehearsal per request

A client names the rehearsal in the `x-cratis-rehearsal` header. Whether Arc accepts it depends on how the host is reached:

| Host | What Arc trusts |
| --- | --- |
| Behind AuthProxy | Only what an `ArcRehearsalProofVerifier` proves AuthProxy wrote: the rehearsal, the overrides and the override permission. A rehearsal header without the proof is refused. |
| Development | The headers as sent, from any caller, with the `widen` override permission. |
| Anywhere else | The application lock `cratis.arc.switching.allow-rehearsal-switching` and the `SwitchingPolicy`. |

Open the application lock and name the roles that may select a rehearsal:

```yaml
cratis:
  arc:
    switching:
      allow-rehearsal-switching: true
      rehearsal-roles: [Tester]
      override-permission: narrow
      override-roles: [Tester]
```

No roles means any authenticated caller; an anonymous caller can never select a rehearsal outside Development. Register your own `SwitchingPolicy` bean to decide differently. A header sent twice, a name that is not valid, or a rehearsal the application does not declare is refused as well. The `x-cratis-branch` header is never read.

A host counts as behind AuthProxy when `cratis.arc.platform-identity.enabled` is on or an `ArcRehearsalProofVerifier` bean is registered. Arc for Kotlin has no built-in verifier of the AuthProxy forwarded-identity proof, so without one such a host refuses every rehearsal header and drops every override.

The rehearsal follows the request into its handler, its query and its observable query, and every coroutine they start. Read it with `currentRehearsal()`, and run work the application starts itself in a rehearsal, such as handling an event of it, with `withRehearsal(context) { ... }`.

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

A caller with an override permission can switch [availability](availability.md) audiences and parts for its own requests in `x-cratis-availability-overrides`. `narrow` switches off only; `widen` switches on and off. Overrides apply on top of the gates, the real grants and the rehearsal preset, and are never stored. A suspension, real or from the preset, is never overridable.

The value is `v1.<manifestVersion>.<bits>`: two bits per entry (`00` none, `01` on, `10` off), packed least significant bit first, in base64url without padding. The entries are the declared audiences prefixed `audience:`, then every module, feature and slice path prefixed `part:`, each sorted ordinal; the version is the first 16 hexadecimal characters of the SHA-256 of the entries joined by line feeds. Build it with `AvailabilityOverrideEncoding.encode(availabilityService.overrideManifest, switches)`. Overrides encoded against another manifest, with the reserved value `11`, or malformed, are dropped and logged; they never fail the request.

`GET /.cratis/availability/model` answers the declared audiences, the entries with their `manifestVersion`, and the overrides of the request as far as the caller may apply them.

## What clients can discover

| Route | Answers |
| --- | --- |
| `GET /.cratis/me` | The identity, plus `rehearsal` (the current one or `null`) and `switching`: `tenant`, `rehearsal` and `user` as `selectable`, `fixed` or `not-allowed`, and `overrides` as the override permission. |
| `GET /.cratis/rehearsals` | The declared rehearsals with `name`, `description`, `grants` and `suspends`. Open in Development, authenticated elsewhere. |
| `GET /.cratis/rehearsals/selectable?purpose=select\|revalidate&rehearsal=<Name>` | `{ "rehearsals": [...], "overridePermission": "none\|narrow\|widen" }` for the caller. AuthProxy calls it to confirm a selection. It needs an authenticated caller and is mapped only when rehearsal switching or an override permission is configured. |

`/.cratis/me` adds `rehearsal` and `switching` only when an identity details provider is registered, because the route exists only then.

## Audit who switched

Arc records each confirmed or refused selection, each refused revalidation, each request a Development host or the switching policy let into a rehearsal, and each use of overrides. The default `Audit` writes an information entry to the `audit` logging category with a stable `eventId` (9100 to 9107) and the subject, tenant, rehearsal and detail as key-value pairs. With the [observability starter](observability.md) and the OpenTelemetry API on the classpath, each record is also a `cratis.audit` event on the current span, and every request span carries `cratis.tenant`, `cratis.rehearsal` and `cratis.selection.elevated`.

Register your own `Audit` bean to send records elsewhere. Only a valid rehearsal name is recorded, and a failure to record is logged and never fails the request.

## What Arc for Kotlin does not do yet

Arc for Kotlin does not verify the AuthProxy forwarded-identity proof itself, does not let a token claim or client registration choose a rehearsal, and does not overlay read models or link rehearsals to Chronicle. The `Chronicle` setting of a rehearsal is declared, not acted on.
