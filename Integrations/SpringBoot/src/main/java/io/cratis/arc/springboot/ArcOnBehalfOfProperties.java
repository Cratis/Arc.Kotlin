// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Accepting on-behalf forwards from Cratis AuthProxy: a support person or agent acting on behalf of another user. Off by
 * default; until it is enabled a request carrying {@code x-cratis-on-behalf-actor} or {@code x-cratis-on-behalf-assertion}
 * gets no identity. Bound from {@code cratis.arc.on-behalf-of}.
 *
 * <p>On-behalf forwards arrive under the AuthProxy signed forwarded identity, so {@code cratis.arc.forwarded-identity}
 * must be enabled too; both its envelope and the RS256 on-behalf assertion must verify.</p>
 */
@ConfigurationProperties("cratis.arc.on-behalf-of")
public final class ArcOnBehalfOfProperties {
    private boolean enabled;
    private String issuer;
    private String audience;
    private String service;
    private Duration clockSkew = Duration.ofSeconds(30);
    private List<SigningKey> signingKeys = new ArrayList<>();

    /** Gets whether Arc accepts on-behalf forwards; defaults to false. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Sets whether Arc accepts on-behalf forwards. */
    public void setEnabled(boolean value) {
        enabled = value;
    }

    /** Gets the issuer the assertion must carry in {@code iss}: AuthProxy's {@code OnBehalf:Attestation:Issuer}. */
    public String getIssuer() {
        return issuer;
    }

    /** Sets the issuer the assertion must carry. */
    public void setIssuer(String value) {
        issuer = value;
    }

    /** Gets the audience the assertion must carry in {@code aud}: AuthProxy's {@code OnBehalf:Attestation:Audience}. */
    public String getAudience() {
        return audience;
    }

    /** Sets the audience the assertion must carry. */
    public void setAudience(String value) {
        audience = value;
    }

    /**
     * Gets the name of this application in AuthProxy's {@code Services} configuration; when set the assertion must carry
     * it in {@code svc}. Empty, the default, leaves {@code svc} unchecked.
     */
    public String getService() {
        return service;
    }

    /** Sets the name of this application in AuthProxy's {@code Services} configuration. */
    public void setService(String value) {
        service = value;
    }

    /** Gets the clock skew allowed when checking {@code nbf} and {@code exp}; defaults to 30 seconds. */
    public Duration getClockSkew() {
        return clockSkew;
    }

    /** Sets the clock skew allowed when checking {@code nbf} and {@code exp}. */
    public void setClockSkew(Duration value) {
        if (value == null || value.isNegative()) {
            throw new IllegalArgumentException("on-behalf-of.clock-skew must be zero or positive.");
        }
        clockSkew = value;
    }

    /** Gets the public keys an assertion may be signed with, selected by its {@code kid}. */
    public List<SigningKey> getSigningKeys() {
        return signingKeys;
    }

    /** Sets the public keys an assertion may be signed with. */
    public void setSigningKeys(List<SigningKey> value) {
        if (value == null) {
            throw new IllegalArgumentException("on-behalf-of.signing-keys cannot be null.");
        }
        signingKeys = new ArrayList<>(value);
    }

    /**
     * A public key an on-behalf assertion may be signed with: an RSA public key of at least 2048 bits in PEM form. A
     * private key is refused, so the signing secret never ends up in the application's configuration.
     */
    public static final class SigningKey {
        private String keyId;
        private String publicKeyPem;

        /** Gets the key identifier, matched against the {@code kid} of the assertion. */
        public String getKeyId() {
            return keyId;
        }

        /** Sets the key identifier. */
        public void setKeyId(String value) {
            keyId = value;
        }

        /** Gets the RSA public key in PEM form. */
        public String getPublicKeyPem() {
            return publicKeyPem;
        }

        /** Sets the RSA public key in PEM form. */
        public void setPublicKeyPem(String value) {
            publicKeyPem = value;
        }
    }
}
