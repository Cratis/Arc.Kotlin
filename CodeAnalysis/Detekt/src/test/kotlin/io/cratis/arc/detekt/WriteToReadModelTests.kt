// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.detekt

import dev.detekt.api.Config
import dev.detekt.test.junit.KotlinCoreEnvironmentTest
import dev.detekt.test.lintWithContext
import dev.detekt.test.TestConfig
import dev.detekt.test.utils.KotlinEnvironmentContainer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Only the annotation identities matter to the rule, so the Chronicle annotations are declared here
 * instead of putting the Chronicle client on the test classpath.
 */
private const val CHRONICLE = """
package io.cratis.chronicle.readModels
annotation class ReadModel(val id: String = "")
"""

private const val PROJECTION = """
package io.cratis.chronicle.projections
annotation class Projection(val id: String = "")
"""

private const val MODELS = """
package app
import io.cratis.chronicle.readModels.ReadModel
import io.cratis.chronicle.projections.Projection
@ReadModel class Order(val id: String)
@Projection class Customer(val id: String)
class Invoice(val id: String)
class Note(val id: String)
"""

@KotlinCoreEnvironmentTest
class WriteToReadModelTests(private val env: KotlinEnvironmentContainer) {
    private val subject = WriteToReadModel(Config.empty)

    private fun lint(body: String, rule: WriteToReadModel = subject) =
        rule.lintWithContext(
            env,
            "package app\nimport org.springframework.data.mongodb.core.MongoOperations\n" +
                "import org.springframework.data.repository.CrudRepository\nimport com.mongodb.client.MongoCollection\n$body",
            MODELS,
            CHRONICLE,
            PROJECTION,
        )

    @Test
    fun `reports an insert through MongoOperations of an annotated read model`() {
        val findings = lint("fun place(template: MongoOperations, order: Order) { template.insert(order) }")
        assertEquals(1, findings.size)
        assertTrue(findings.single().message.contains("'insert' writes to read model 'Order'"))
    }

    @Test
    fun `reports a projection annotated model`() {
        assertEquals(1, lint("fun place(template: MongoOperations, customer: Customer) { template.save(customer) }").size)
    }

    @Test
    fun `reports a removal named by a class argument`() {
        assertEquals(1, lint("fun clear(template: MongoOperations) { template.dropCollection(Order::class.java) }").size)
    }

    @Test
    fun `reports a write through a repository of a read model`() {
        val findings = lint("fun place(orders: CrudRepository<Order, String>, order: Order) { orders.save(order) }")
        assertEquals(1, findings.size)
    }

    @Test
    fun `reports a write through the driver collection`() {
        assertEquals(1, lint("fun place(orders: MongoCollection<Order>, order: Order) { orders.insertOne(order) }").size)
    }

    @Test
    fun `reports a model named in the configuration`() {
        val configured = WriteToReadModel(TestConfig("models" to listOf("app.Invoice")))
        assertEquals(1, lint("fun place(template: MongoOperations, invoice: Invoice) { template.insert(invoice) }", configured).size)
    }

    @Test
    fun `ignores a model Chronicle does not back`() {
        assertEquals(0, lint("fun place(template: MongoOperations, note: Note) { template.insert(note) }").size)
    }

    @Test
    fun `ignores reads`() {
        val body = "fun read(template: MongoOperations, orders: CrudRepository<Order, String>) { " +
            "template.findAll(Order::class.java); orders.findAll(); orders.findById(\"1\") }"
        assertEquals(0, lint(body).size)
    }

    @Test
    fun `ignores a call that is not on a storage type`() {
        assertEquals(0, lint("fun place(list: MutableList<Order>, order: Order) { list.add(order) }").size)
    }
}
