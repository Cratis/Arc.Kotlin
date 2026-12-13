// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot

import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Runs every case of the published signed forwarded identity v2 vectors (Arc .NET
 * `Documentation/backend/csharp/asp-net-core/forwarded-identity-v2/forwarded-identity-v2-vectors.json`) through the
 * verifier, as the reference consumer does: fresh replay state per case unless a `replayGroup` shares one store, the
 * simulated store availability, and the simulated verified-bearer result. Accepted cases also compare the canonical
 * bytes with the bytes the producer signed.
 */
class ArcForwardedIdentityV2VectorTests {
    @Test
    fun `every published vector has its expected outcome and every accepted case its exact canonical bytes`() {
        val mismatches = ArrayList<String>()
        var canonicalMatches = 0
        val groups = HashMap<String, ForwardedIdentityNonceStore>()
        for (case in fixture.get("cases")) {
            val inputs = case.get("inputs")
            val name = case.get("name").stringValue()
            val shared = ProcessLocalForwardedIdentityNonceStore()
            val group = case.get("replayGroup")?.takeIf { !it.isNull }?.stringValue()
            val store = if (group == null) shared else groups.getOrPut(group) { shared }
            val available = inputs.get("storeAvailable").booleanValue() && !inputs.get("storeFull").booleanValue()
            val vectorStore = ForwardedIdentityNonceStore { aud, kid, nonce, timestamp, now ->
                if (available) store.reserve(aud, kid, nonce, timestamp, now) else ForwardedIdentityNonceReservation.UNAVAILABLE
            }
            val settings = settings(inputs)
            val request = request(case)
            val verifier = ForwardedIdentityV2Verifier(
                vectorStore,
                bearerVerifier(inputs.get("verifiedBearer")),
                Clock.fixed(Instant.ofEpochSecond(inputs.get("now").longValue()), ZoneOffset.UTC)
            )
            val result = verifier.verify(settings, request)
            val actual = Triple(
                if (result.rejection == null) "accept" else "reject",
                result.rejection?.wire ?: "ok",
                result.bearer?.let { if (it.kind == ForwardedBearerKind.PERSONAL_ACCESS_TOKEN) "pat-verifier" else "oauth-verifier" }
            )
            val expected = case.get("expected")
            val wanted = Triple(
                expected.get("result").stringValue(),
                expected.get("reason").stringValue(),
                expected.get("callerSource")?.takeIf { !it.isNull }?.stringValue()
            )
            if (actual != wanted) mismatches += "$name: expected $wanted, got $actual"
            if (wanted.first == "accept") {
                val bytes = ForwardedIdentityV2Canonicalization.create(settings, request, case.get("envelope").stringValue().split('.')).bytes
                if (bytes.contentEquals(case.get("signingInput").stringValue().toByteArray(StandardCharsets.UTF_8))) {
                    canonicalMatches++
                } else {
                    mismatches += "$name: canonical bytes differ"
                }
            }
        }
        assertEquals(emptyList<String>(), mismatches)
        assertEquals(220, fixture.get("cases").size())
        assertEquals(fixture.get("cases").count { it.get("expected").get("result").stringValue() == "accept" }, canonicalMatches)
    }

    private fun settings(inputs: JsonNode): ForwardedIdentityV2Settings {
        val keys = LinkedHashMap<String, ForwardedIdentityV2PublicKey>()
        for (key in fixture.get("testKeys")) {
            for (id in key.get("keyIds")) keys[id.stringValue()] = ForwardedIdentityV2PublicKey.fromPem(id.stringValue(), key.get("publicKeyPem").stringValue())
        }
        return ForwardedIdentityV2Settings(
            inputs.get("aud").stringValue(),
            inputs.get("realmIssuer").stringValue(),
            inputs.get("tenantHeader").stringValue(),
            keys
        )
    }

    private fun request(case: JsonNode): ForwardedIdentityV2Request {
        val inputs = case.get("inputs")
        val headers = ArrayList<ForwardedIdentityV2Header>()
        inputs.get("headers").forEach { headers += ForwardedIdentityV2Header(it.get("name").stringValue(), it.get("value").stringValue()) }
        headers += ForwardedIdentityV2Header(ForwardedIdentityV2Headers.SIGNATURE_HEADER, case.get("envelope").stringValue())
        return ForwardedIdentityV2Request(
            inputs.get("method").stringValue(),
            inputs.get("path").stringValue(),
            headers,
            inputs.get("replaySensitive").booleanValue(),
            inputs.get("authenticatedTls").booleanValue()
        )
    }

    // The simulated result of the bearer's own verifier: accepted only for the verifier the case names.
    private fun bearerVerifier(result: JsonNode?): ForwardedBearerVerifier = ForwardedBearerVerifier { kind, _ ->
        val verifier = if (kind == ForwardedBearerKind.PERSONAL_ACCESS_TOKEN) "pat-verifier" else "oauth-verifier"
        if (result == null || result.isNull || !result.get("accepted").booleanValue() || result.get("verifier").stringValue() != verifier) {
            null
        } else {
            val account = result.get("accountKey")
            VerifiedForwardedBearer(kind, account.get("issuer").stringValue(), account.get("subject").stringValue(), "persisted-person", "verified-bearer-id", setOf("bearer-only"))
        }
    }

    private companion object {
        val fixture: JsonNode = JsonMapper.builder().build().readTree(
            ArcForwardedIdentityV2VectorTests::class.java.getResourceAsStream("/forwarded-identity-v2/forwarded-identity-v2-vectors.json")
        )
    }
}
