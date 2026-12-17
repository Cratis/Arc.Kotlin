// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

@file:OptIn(KaContextParameterApi::class)

package io.cratis.arc.detekt

import dev.detekt.api.Config
import dev.detekt.api.Configuration
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import dev.detekt.api.config
import org.jetbrains.kotlin.analysis.api.KaContextParameterApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.allSupertypes
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Reports application code that writes a Chronicle-backed read model through its storage.
 *
 * A read model that a Chronicle projection or reducer builds changes by appending events. A write through its
 * MongoDB collection, Spring Data repository or `MongoOperations` bypasses the events that explain the state and is
 * replaced the next time the model is replayed.
 *
 * A class is a Chronicle-backed read model when it is annotated with `@ReadModel` or `@Projection`, or when it is
 * listed in [models] by its fully qualified name, which is how a model built by an `IProjectionFor` or a `@Reducer` is
 * named. Reads, and writes to every other type, are not reported.
 *
 * This is a guardrail on statically visible calls, not a security boundary.
 *
 * <noncompliant>
 * fun place(orders: MongoOperations, order: Order) { orders.insert(order) }
 * </noncompliant>
 *
 * <compliant>
 * fun place(order: Order) = OrderPlaced(order.id)
 * </compliant>
 */
class WriteToReadModel(config: Config) :
    Rule(
        config,
        "Only the Chronicle projection or reducer of a read model may write it. Append an event instead.",
    ),
    RequiresAnalysisApi {

    @Configuration("Fully qualified names of read models that annotations cannot identify, such as those built by an IProjectionFor or a @Reducer.")
    private val models: List<String> by config(emptyList<String>())

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        check(expression)
    }

    private fun check(expression: KtCallExpression) {
        analyze(expression) {
            System.err.println("DBG expr=${expression.text} raw=${expression.resolveToCall()}")
            val call = expression.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>() ?: return
            val symbol = call.partiallyAppliedSymbol.symbol
            val name = symbol.callableId?.callableName?.asString() ?: return
            val receiver = call.partiallyAppliedSymbol.dispatchReceiver?.type
                ?: call.partiallyAppliedSymbol.extensionReceiver?.type
                ?: return
            System.err.println("DBG name=$name receiver=$receiver supers=${receiver.allSupertypes.toList()}")
            val storage = storageOf(receiver) ?: return
            if (name !in storage.writes) return

            val candidates = buildList {
                add(receiver)
                addAll(call.typeArgumentsMapping.values)
                (call as? KaFunctionCall<*>)?.combinedArgumentMapping?.keys?.forEach { argument -> argument.expressionType?.let(::add) }
            }
            val model = candidates.flatMap { it.mentioned() }.firstOrNull { it.isBackedReadModel() } ?: return
            report(
                Finding(
                    Entity.from(expression),
                    "'$name' writes to read model '${model.name?.asString()}', which only its Chronicle projection " +
                        "or reducer may change. Append an event instead."
                )
            )
        }
    }

    context(_: KaSession)
    private fun storageOf(type: KaType): Storage? {
        val ids = (sequenceOf(type) + type.allSupertypes).mapNotNull { (it as? KaClassType)?.classId?.asSingleFqName()?.asString() }
        return ids.firstNotNullOfOrNull { Storage.byClass[it] }
    }

    /** The classes a type is made of: itself and everything in its type arguments, such as `Class<Order>` or `List<Order>`. */
    context(_: KaSession)
    private fun KaType.mentioned(): Sequence<KaClassSymbol> = sequence {
        if (this@mentioned !is KaClassType) return@sequence
        (symbol as? KaClassSymbol)?.let { yield(it) }
        typeArguments.forEach { projection: KaTypeProjection -> projection.type?.let { yieldAll(it.mentioned()) } }
    }

    context(_: KaSession)
    private fun KaClassSymbol.isBackedReadModel(): Boolean =
        classId?.asSingleFqName()?.asString() in models || chronicleAnnotations.any { annotations.contains(it) }

    private enum class Storage(val classes: List<String>, val writes: Set<String>) {
        SpringOperations(
            listOf(
                "org.springframework.data.mongodb.core.MongoOperations",
                "org.springframework.data.mongodb.core.ReactiveMongoOperations",
                "org.springframework.data.mongodb.core.ExecutableInsertOperation",
                "org.springframework.data.mongodb.core.ExecutableUpdateOperation",
                "org.springframework.data.mongodb.core.ExecutableRemoveOperation",
            ),
            setOf(
                "insert", "insertAll", "save", "remove", "upsert", "updateFirst", "updateMulti", "update", "findAndModify",
                "findAndReplace", "findAndRemove", "findAllAndRemove", "dropCollection", "bulkOps", "replace",
            ),
        ),
        Repository(
            listOf(
                "org.springframework.data.repository.CrudRepository",
                "org.springframework.data.repository.reactive.ReactiveCrudRepository",
                "org.springframework.data.repository.kotlin.CoroutineCrudRepository",
            ),
            setOf("save", "saveAll", "insert", "delete", "deleteAll", "deleteById", "deleteAllById"),
        ),
        Driver(
            listOf("com.mongodb.client.MongoCollection", "com.mongodb.kotlin.client.coroutine.MongoCollection", "com.mongodb.kotlin.client.MongoCollection"),
            setOf(
                "insertOne", "insertMany", "replaceOne", "updateOne", "updateMany", "deleteOne", "deleteMany", "findOneAndUpdate",
                "findOneAndReplace", "findOneAndDelete", "bulkWrite", "drop", "renameCollection",
            ),
        );

        companion object {
            val byClass: Map<String, Storage> = entries.flatMap { storage -> storage.classes.map { it to storage } }.toMap()
        }
    }

    private companion object {
        val chronicleAnnotations = listOf(
            ClassId.fromString("io/cratis/chronicle/readModels/ReadModel"),
            ClassId.fromString("io/cratis/chronicle/projections/Projection"),
        )
    }
}
