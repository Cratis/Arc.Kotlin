// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.util.PriorityQueue

/**
 * A nonce store for one process: replicas and restarts do not share it, so it is a development and single-instance
 * choice, never fleet-wide replay protection. Reservations live through `timestamp + 60` seconds; when [capacity] live
 * reservations exist, new ones are refused rather than evicting a live entry.
 */
public class ProcessLocalForwardedIdentityNonceStore @JvmOverloads constructor(
    private val capacity: Int = DEFAULT_CAPACITY
) : ForwardedIdentityNonceStore {
    private val entries = HashSet<Triple<String, String, String>>()
    private val expirations = HashMap<Long, MutableList<Triple<String, String, String>>>()
    private val expiryOrder = PriorityQueue<Long>()

    init {
        require(capacity > 0) { "capacity must be greater than zero." }
    }

    @Synchronized
    override fun reserve(aud: String, kid: String, nonce: String, timestamp: Long, now: Long): ForwardedIdentityNonceReservation {
        while (expiryOrder.isNotEmpty() && expiryOrder.peek() < now) {
            val expiry = expiryOrder.poll()
            expirations.remove(expiry)?.forEach(entries::remove)
        }
        val key = Triple(aud, kid, nonce)
        if (entries.contains(key)) return ForwardedIdentityNonceReservation.REPLAYED
        if (entries.size >= capacity) return ForwardedIdentityNonceReservation.UNAVAILABLE
        // Accepted timestamps are at most now + 30, so this never overflows for a verified envelope.
        val expiresAt = if (timestamp > Long.MAX_VALUE - RETENTION_SECONDS) Long.MAX_VALUE else timestamp + RETENTION_SECONDS
        expirations.getOrPut(expiresAt) {
            expiryOrder.add(expiresAt)
            ArrayList()
        }.add(key)
        entries.add(key)
        return ForwardedIdentityNonceReservation.RESERVED
    }
}

private const val DEFAULT_CAPACITY = 100_000
private const val RETENTION_SECONDS = 60L
