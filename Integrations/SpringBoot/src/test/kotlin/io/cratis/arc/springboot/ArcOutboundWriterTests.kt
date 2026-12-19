// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

internal class ArcOutboundWriterTests {
    @Test
    fun `a failure starting work after Connected is logged without arguments and aborts the connection`() {
        val argument = "private-query-argument"
        val uncaught = CompletableDeferred<Throwable>()
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + CoroutineExceptionHandler { _, exception -> uncaught.complete(exception) })
        val frames = ConcurrentLinkedQueue<String>()
        val releases = AtomicInteger()
        val ownerClosed = AtomicBoolean()
        val transportClosed = AtomicBoolean()
        val logger = LoggerFactory.getLogger(ArcOutboundWriter::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        try {
            val writer = ArcOutboundWriter(
                scope, 2, 5_000,
                write = { frames.add(it) },
                release = { releases.incrementAndGet() },
                closeTransport = { transportClosed.set(true) }
            )
            writer.attachOwner { ownerClosed.set(true) }
            val children = parent.children.toList()
            assertTrue(writer.send("Connected", afterWrite = {
                throw IllegalStateException(argument, IllegalArgumentException(argument))
            }) { error("Connected did not fit in the outbound buffer") })
            assertTrue(writer.send("Ping") { error("Ping did not fit in the outbound buffer") })
            writer.start()
            runBlocking { withTimeout(5_000) { children.joinAll() } }

            assertEquals(listOf("Connected"), frames.toList())
            assertEquals(1, releases.get())
            assertTrue(ownerClosed.get())
            assertTrue(transportClosed.get())
            assertFalse(uncaught.isCompleted)
            val event = appender.list.single()
            assertEquals(Level.ERROR, event.level)
            assertFalse(event.formattedMessage.contains(argument))
            assertNull(event.throwableProxy)
        } finally {
            parent.cancel()
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}
