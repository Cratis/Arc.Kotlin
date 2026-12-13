// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The AuthProxy signed forwarded identity, versions v1 and v3. Off by default. Bound from
 * {@code cratis.arc.forwarded-identity}. Configure the secrets through a secret provider, never in a committed file.
 */
@ConfigurationProperties("cratis.arc.forwarded-identity")
public final class ArcForwardedIdentityProperties {
    private boolean enabled;
    private String audience;
    private List<Key> keys = new ArrayList<>();

    /** Gets whether Arc verifies the signed forwarded identity; defaults to false. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Sets whether Arc verifies the signed forwarded identity. */
    public void setEnabled(boolean value) {
        enabled = value;
    }

    /** Gets the audience the signer binds every envelope to; this application's integration audience. */
    public String getAudience() {
        return audience;
    }

    /** Sets the audience the signer binds every envelope to. */
    public void setAudience(String value) {
        audience = value;
    }

    /** Gets the verification keys; one to eight, with distinct key identifiers. */
    public List<Key> getKeys() {
        return keys;
    }

    /** Sets the verification keys. */
    public void setKeys(List<Key> value) {
        if (value == null) {
            throw new IllegalArgumentException("forwarded-identity.keys cannot be null.");
        }
        keys = new ArrayList<>(value);
    }

    /** One verification key: its identifier and 32 random bytes, standard-base64 encoded. */
    public static final class Key {
        private String keyId;
        private String secretBase64;

        /** Gets the case-sensitive key identifier, matching {@code [A-Za-z0-9_-]{1,64}}. */
        public String getKeyId() {
            return keyId;
        }

        /** Sets the key identifier. */
        public void setKeyId(String value) {
            keyId = value;
        }

        /** Gets the secret: exactly 32 random bytes, standard-base64 encoded. */
        public String getSecretBase64() {
            return secretBase64;
        }

        /** Sets the secret. */
        public void setSecretBase64(String value) {
            secretBase64 = value;
        }

        @Override
        public String toString() {
            return "Key[keyId=" + keyId + ", secretBase64=<redacted>]";
        }
    }
}
