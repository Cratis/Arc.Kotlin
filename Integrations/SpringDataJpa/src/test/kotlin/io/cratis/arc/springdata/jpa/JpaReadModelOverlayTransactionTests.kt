// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa

import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlays
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@SpringBootTest(
    classes = [JpaIntegrationTestApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = [
        "spring.datasource.url=jdbc:h2:mem:arc-jpa-overlay-transaction",
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.connection-timeout=1000",
    ],
)
internal class JpaReadModelOverlayTransactionTests {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Test
    fun `a transactional query sees uncommitted overlay rows with one pooled connection`() {
        jdbc.execute("CREATE TABLE PRICES (ID INT PRIMARY KEY, AMOUNT INT)")
        jdbc.execute("CREATE TABLE \"PRICES~staging\" (ID INT PRIMARY KEY, AMOUNT INT)")
        jdbc.update("INSERT INTO PRICES VALUES (1, 10)")
        val staging = ReadModelOverlay.forRehearsal(RehearsalName("Staging"))
        val transaction = TransactionTemplate(transactionManager)

        transaction.executeWithoutResult { status ->
            jdbc.update("INSERT INTO \"PRICES~staging\" VALUES (1, 20)")

            assertEquals(10, amount())
            ReadModelOverlays.enter(staging).use { assertEquals(20, amount()) }

            status.setRollbackOnly()
        }

        transaction.executeWithoutResult {
            ReadModelOverlays.enter(staging).use { assertEquals(10, amount()) }
        }
    }

    private fun amount(): Int =
        entityManager.createNativeQuery("select p.amount from prices p where p.id = 1").singleResult as Int
}
