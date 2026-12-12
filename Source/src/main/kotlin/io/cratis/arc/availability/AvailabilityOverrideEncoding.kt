// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.availability

import java.util.Base64

/**
 * The v1 text form of availability overrides: `v1.<manifestVersion>.<base64url bits without padding>`.
 *
 * Every entry of the [AvailabilityOverrideManifest] gets two bits in entry order, packed least significant bit first into
 * bytes: `00` none, `01` on, `10` off, `11` reserved. Trailing zero bytes may be left out.
 */
public object AvailabilityOverrideEncoding {
    /** The encoding version. */
    public const val VERSION: String = "v1"

    /** The longest value that is decoded. */
    public const val MAXIMUM_LENGTH: Int = 16384

    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val hex = Regex("^[0-9a-f]{16}$")
    private val base64Url = Regex("^[A-Za-z0-9_-]*$")

    /** Encodes the [switches] by entry against [manifest]; entries it does not hold are left out. */
    @JvmStatic
    public fun encode(manifest: AvailabilityOverrideManifest, switches: Map<String, AvailabilitySwitch>): String {
        val bytes = ByteArray(byteCount(manifest.entries.size))
        manifest.entries.forEachIndexed { index, entry ->
            val value = switches[entry] ?: AvailabilitySwitch.None
            if (value != AvailabilitySwitch.None) {
                bytes[index / 4] = (bytes[index / 4].toInt() or (value.bits shl shiftOf(index))).toByte()
            }
        }
        var length = bytes.size
        while (length > 0 && bytes[length - 1].toInt() == 0) length--
        return "$VERSION.${manifest.version}.${encoder.encodeToString(bytes.copyOf(length))}"
    }

    /** Decodes [text] against [manifest]. */
    @JvmStatic
    public fun decode(text: String?, manifest: AvailabilityOverrideManifest): AvailabilityOverrideDecoding {
        if (text == null || text.length > MAXIMUM_LENGTH) return failed(OverrideDecodeFailure.Malformed)
        val parts = text.split('.')
        if (parts.size != 3) return failed(OverrideDecodeFailure.Malformed)
        if (parts[0] != VERSION) return failed(OverrideDecodeFailure.UnsupportedEncoding)
        if (!hex.matches(parts[1])) return failed(OverrideDecodeFailure.Malformed)
        if (parts[1] != manifest.version) return failed(OverrideDecodeFailure.ManifestVersionMismatch)
        val entries = manifest.entries
        val bytes = decodeBase64Url(parts[2]) ?: return failed(OverrideDecodeFailure.Malformed)
        if (bytes.size > byteCount(entries.size) || hasBitsBeyondEntries(bytes, entries.size)) return failed(OverrideDecodeFailure.Malformed)

        val enabledAudiences = ArrayList<String>()
        val disabledAudiences = ArrayList<String>()
        val enabledPaths = ArrayList<String>()
        val disabledPaths = ArrayList<String>()
        var index = 0
        while (index < entries.size && index / 4 < bytes.size) {
            val value = (bytes[index / 4].toInt() shr shiftOf(index)) and 3
            if (value == 3) return failed(OverrideDecodeFailure.UnassignedSwitchValue)
            if (value != 0) {
                val on = value == AvailabilitySwitch.On.bits
                val entry = entries[index]
                when {
                    entry.startsWith(AvailabilityOverrideManifest.AUDIENCE_PREFIX) ->
                        (if (on) enabledAudiences else disabledAudiences) += entry.removePrefix(AvailabilityOverrideManifest.AUDIENCE_PREFIX)
                    entry.startsWith(AvailabilityOverrideManifest.PART_PREFIX) ->
                        (if (on) enabledPaths else disabledPaths) += entry.removePrefix(AvailabilityOverrideManifest.PART_PREFIX)
                }
            }
            index++
        }
        return AvailabilityOverrideDecoding(AvailabilityOverrides(enabledAudiences, disabledAudiences, enabledPaths, disabledPaths).normalized(), null)
    }

    private fun failed(failure: OverrideDecodeFailure) = AvailabilityOverrideDecoding(null, failure)

    private fun byteCount(entries: Int) = (entries * 2 + 7) / 8

    private fun shiftOf(index: Int) = (index % 4) * 2

    private fun hasBitsBeyondEntries(bytes: ByteArray, entries: Int): Boolean {
        val usedBits = entries * 2
        if (bytes.size * 8 <= usedBits) return false
        val last = bytes.last().toInt() and 0xff
        val usedInLast = usedBits - (bytes.size - 1) * 8
        return if (usedInLast <= 0) last != 0 else (last shr usedInLast) != 0
    }

    // Only the canonical spelling is accepted: the unused bits of the last character must be zero.
    private fun decodeBase64Url(value: String): ByteArray? {
        if (value.length % 4 == 1 || !base64Url.matches(value)) return null
        val bytes = try {
            decoder.decode(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (encoder.encodeToString(bytes) == value) bytes else null
    }
}
