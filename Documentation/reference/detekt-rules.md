---
title: detekt rules
description: Use the Arc detekt rule set to find Kotlin and Java-callable code that writes a Chronicle-backed read model through MongoDB, Spring Data or a repository.
---

`io.cratis:arc-detekt` is a detekt rule set for Arc. It adds `WriteToReadModel`, which is the Kotlin counterpart of
[ARCCHR0041](/arc/backend/csharp/chronicle/code-analysis/arcchr0041/) on .NET. It is separate from the
[KSP diagnostics](diagnostics.md): KSP sees declarations, and this rule needs to see the calls in function bodies.

## Why this rule exists

A read model that a Chronicle projection or reducer builds changes by appending events. A write through its MongoDB
collection bypasses the events that explain the state, and the next replay replaces it. The rule reports such a
write on the standard types, so you keep injecting `MongoOperations`, a Spring Data repository or a `MongoCollection`
as you do today. No wrapper type is needed.

## Set it up

The rule uses detekt's type resolution, so it runs in the type-resolving tasks (`detektMain`, `detektTest`), not in the plain
`detekt` task. It needs detekt **2.0 alpha.7**, which is built against the same Kotlin 2.4 baseline Arc pins.

```kotlin
dependencies {
    detektPlugins("io.cratis:arc-detekt:<version>")
}
```

Enable it in your detekt configuration:

```yaml
arc:
  WriteToReadModel:
    active: true
    # Read models that annotations cannot identify (see below).
    models:
      - com.example.shop.Invoice
```

## What is reported

A class is a Chronicle-backed read model when it is annotated with `@ReadModel` or `@Projection`, or when its fully
qualified name is in `models`. Use `models` for a model that an `IProjectionFor` or a `@Reducer` builds, because the
rule works on one call at a time and does not index your projections.

| Storage | Reported operations |
| --- | --- |
| `MongoOperations`, `ReactiveMongoOperations` | `insert`, `insertAll`, `save`, `remove`, `upsert`, `updateFirst`, `updateMulti`, `update`, `findAndModify`, `findAndReplace`, `findAndRemove`, `findAllAndRemove`, `dropCollection`, `bulkOps`, `replace` |
| `CrudRepository`, `MongoRepository` and the reactive and coroutine variants | `save`, `saveAll`, `insert`, `delete`, `deleteAll`, `deleteById`, `deleteAllById` |
| `com.mongodb.client.MongoCollection` and the Kotlin driver's `MongoCollection` | `insertOne`, `insertMany`, `replaceOne`, `updateOne`, `updateMany`, `deleteOne`, `deleteMany`, `findOneAndUpdate`, `findOneAndReplace`, `findOneAndDelete`, `bulkWrite`, `drop`, `renameCollection` |

The model is found from the receiver's type arguments (`MongoCollection<Order>`, `CrudRepository<Order, String>`),
from the type of an argument (`insert(order)`), and from a class argument (`dropCollection(Order::class.java)`).
Reads, and writes to a type Chronicle does not back, are not reported.

```kotlin
// Instead of: template.insert(order)
return OrderPlaced(order.id)
```

## Boundaries

This is a guardrail on statically visible calls, not a security boundary. It does not follow a collection stored
in an untyped variable, a name computed at runtime, `MongoTemplate.executeCommand`, a client you build yourself, or
Java sources. Suppress a deliberate write with `@Suppress("WriteToReadModel")`. The same rule exists for .NET,
TypeScript, Python, Go and Elixir.
