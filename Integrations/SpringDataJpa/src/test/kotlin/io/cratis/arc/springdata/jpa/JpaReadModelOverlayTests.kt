// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springdata.jpa

import io.cratis.arc.rehearsals.RehearsalName
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlay
import io.cratis.arc.rehearsals.readmodels.ReadModelOverlayLayer
import io.cratis.arc.springdata.jpa.overlays.ChronicleJpaReadModelTombstones
import io.cratis.arc.springdata.jpa.overlays.JpaReadModelTombstones
import io.cratis.arc.springdata.jpa.overlays.OverlayTableNames
import io.cratis.arc.springdata.jpa.overlays.ReadModelOverlayStatementInspector
import io.cratis.arc.springdata.jpa.springboot.ArcSpringDataJpaAutoConfiguration
import java.util.function.Supplier
import javax.sql.DataSource
import org.hibernate.resource.jdbc.spi.StatementInspector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.jdbc.datasource.DriverManagerDataSource

class JpaReadModelOverlayTests {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ArcSpringDataJpaAutoConfiguration::class.java))
        .withBean(DataSource::class.java, { mock(DataSource::class.java) })

    @Test
    fun `hibernate reads through read model overlays, after an inspector the application configures`() {
        runner.run { context ->
            val customizer = context.getBean("arcJpaReadModelOverlays", HibernatePropertiesCustomizer::class.java)
            assertSame(JpaReadModelTombstones.NONE, context.getBean(JpaReadModelTombstones::class.java))

            val alone = HashMap<String, Any>()
            customizer.customize(alone)
            assertTrue(alone[INSPECTOR] is ReadModelOverlayStatementInspector)

            val seen = ArrayList<String>()
            val composed = HashMap<String, Any>(mapOf(INSPECTOR to StatementInspector { sql -> seen += sql; "$sql -- inspected" }))
            customizer.customize(composed)
            assertEquals("select 1 -- inspected", (composed[INSPECTOR] as StatementInspector).inspect("select 1"))
            assertEquals(listOf("select 1"), seen)

            val named = HashMap<String, Any>(mapOf(INSPECTOR to "com.example.Inspector"))
            assertThrows(IllegalStateException::class.java) { customizer.customize(named) }
        }
    }

    @Test
    fun `an application replaces the overlays`() {
        val replacement = HibernatePropertiesCustomizer { }
        runner.withBean("arcJpaReadModelOverlays", HibernatePropertiesCustomizer::class.java, { replacement }).run { context ->
            assertSame(replacement, context.getBean("arcJpaReadModelOverlays"))
        }
    }

    @Test
    fun `production queries and writes are left alone`() {
        val inspector = ReadModelOverlayStatementInspector(mock(DataSource::class.java))
        assertEquals("select * from prices", inspector.inspect("select * from prices"))
        val inRehearsal = ReadModelOverlayStatementInspector(
            mock(DataSource::class.java),
            JpaReadModelTombstones.NONE,
            Supplier { ReadModelOverlay.forRehearsal(RehearsalName("Staging")) }
        )
        assertEquals("update prices set amount = 1", inRehearsal.inspect("update prices set amount = 1"))
    }

    @Test
    fun `a query in a rehearsal reads the rehearsal's rows over production's`() {
        val dataSource = DriverManagerDataSource("jdbc:h2:mem:overlays;DB_CLOSE_DELAY=-1", "sa", "")
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE PRICES (ID VARCHAR(10) PRIMARY KEY, AMOUNT INT)")
                statement.execute("INSERT INTO PRICES VALUES ('a', 1), ('b', 2), ('c', 3)")
                statement.execute("CREATE TABLE \"PRICES~staging\" (ID VARCHAR(10) PRIMARY KEY, AMOUNT INT)")
                statement.execute("INSERT INTO \"PRICES~staging\" VALUES ('b', 20)")
            }
        }
        val inspector = ReadModelOverlayStatementInspector(
            dataSource,
            { layer, table -> if (layer.suffix == "staging" && table == "PRICES") listOf("c") else emptyList() },
            Supplier { ReadModelOverlay.forRehearsal(RehearsalName("Staging")) }
        )

        val sql = inspector.inspect("select p1_0.id, p1_0.amount from prices p1_0 order by p1_0.id")
        val rows = dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { result -> buildList { while (result.next()) add(result.getString(1) to result.getInt(2)) } }
            }
        }

        assertEquals(listOf("a" to 1, "b" to 20), rows)
    }

    @Test
    fun `long names are clipped the way Chronicle clips them`() {
        assertEquals("prices~staging", OverlayTableNames.of("prices", "staging", postgreSql = true))
        val clipped = OverlayTableNames.of("a".repeat(60), "staging", postgreSql = true)
        assertEquals(63, clipped.length)
        assertTrue(clipped.endsWith("~staging"))
        assertTrue(clipped.matches(Regex("a+~[0-9a-f]{16}~staging")))
    }

    @Test
    fun `tombstones are located with the event store data of the layer`() {
        val tombstones = ChronicleJpaReadModelTombstones({ throw UnsupportedOperationException() }, "chronicle", "Shop", Supplier { "tenant-a" })
        val staging = ReadModelOverlayLayer.forRehearsal(RehearsalName("Staging"))
        val branch = ReadModelOverlayLayer.forBranch("zklycewkdo", null)
        val branchOfStaging = ReadModelOverlayLayer.forBranch("zklycewkdo", RehearsalName("Staging"))

        assertEquals("chronicle+es+Shop+tenant-a~staging", tombstones.databaseFor(staging))
        assertEquals("BranchTombstones", tombstones.tableFor(staging))
        assertEquals("chronicle+es+Shop+tenant-a", tombstones.databaseFor(branch))
        assertEquals("BranchTombstones~zklycewkdo", tombstones.tableFor(branch))
        assertEquals("chronicle+es+Shop+tenant-a~staging", tombstones.databaseFor(branchOfStaging))
    }

    private companion object {
        const val INSPECTOR = "hibernate.session_factory.statement_inspector"
    }
}
