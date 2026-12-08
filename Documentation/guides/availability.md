---
title: Availability
description: Decide which commands and read models are offered to a caller, by audience, condition and suspension, before authorization, and let clients navigate the answer as a tree.
---

Authorization asks who may call. Availability asks what is offered at all: a feature on a paid plan, a preview for some tenants, a part an operator switched off. A part that is not available is refused as such before authorization, validation or the handler runs, and clients can ask what is not available to the caller and hide it.

## Turn it on

Declare an `AvailabilityOptions` bean. Without it everything is available and nothing is decided.

```kotlin
@Configuration
class AvailabilityConfiguration {
    @Bean
    fun memory() = InMemoryAvailability()

    @Bean
    fun availability(memory: InMemoryAvailability) = AvailabilityOptions(
        definition = AvailabilityDefinition(
            blocks = mapOf("Paid" to AvailabilityExpression.availableFor("Plus", "Admin")),
            scopes = mapOf("com.example.fleet.billing" to AvailabilityExpression.availableWith("Paid"))
        ),
        audienceSource = memory,
        suspensionSource = memory
    )
}
```

An `AudienceSource` says which audiences the caller holds, and a `SuspensionSource` which paths an operator switched off. Both are `suspend` functions, and either can also implement `AvailabilityChangeSource` so open observers decide again at once. If a source throws, the decision cannot be made: the caller gets 503 with `isRetryable`, never a denial.

## Gate a part

```kotlin
@AvailableFor("Plus")
@AvailableNot("Trial")
data class DockVessel(val vesselId: String)
```

| Declaration | The gate opens when |
| --- | --- |
| `@AvailableFor("Plus", "Admin")` | the caller holds any of the audiences |
| `@AvailableNot("Trial")` | the caller does not hold the audience |
| `@AvailableWith("Paid")` | the named block of the definition holds |

Stacked declarations all have to hold. A gate can also be declared in the definition by the fully qualified name of a command or query (`parts`), and a `scope` gates every part whose package is or starts with the namespace. Conditions over the context (`availableWhen("arguments.vesselId", ComparisonOperator.Equal, "v1")`, over `tenant`, `identity`, `arguments` or a value your `values` provide) can be used wherever a gate can. Only an available outcome opens a gate: an unknown, such as a missing value, denies exactly as unavailable does. A suspended path closes every part below it first, whatever the gates say.

A refused part answers 403 with `isAuthorized: false` and `authorizationFailureReason` `NotAvailable` or `Suspended`.

## What clients see

`GET /.cratis/availability` is an observable query that lists what is not available to the caller (`name`, `module`, `feature`, `slice`, `reason`) and sends it again when it changes. `?part=<name>&arguments=<json>` asks about one part.

Clients also navigate the structure as a tree: a module, feature, sub-feature or slice is available when at least one part below it is. For that they need to know which parts sit below which level, so write the tree next to your generated proxies:

```kotlin
File("frontend/src/generated/availability.ts").writeText(availabilityService.tree())
```

```typescript
export const availability = {
    Fleet: {
        Vessels: { Docking: { DockVessel: 'com.example.fleet.vessels.docking.DockVessel' } }
    }
} as const;
```

The levels are the package after the leading segments skipped for routes (`cratis.arc.endpoints.segments-to-skip-for-route`). `isAvailable` and `reason` are members of every node on the client, so a level or part cannot be named like that; generating the tree throws `AvailabilityTreeException` and says which. React clients pass the tree to `useAvailability`.

## The manifest

`AvailabilityManifest.decode(json).decide(name, context)` decides a part of the shared `cratis-availability-manifest` (version 1), which is what the shared vectors of Cratis/Arc run in `AvailabilityVectorsTest`.
