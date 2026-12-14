// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The AuthProxy signed forwarded identity: versions v1 and v3 (HMAC-SHA256), version v2 (ES256) and client-certificate
 * admission of the forwarding hop. All off by default. Bound from {@code cratis.arc.forwarded-identity}. Configure the
 * secrets through a secret provider, never in a committed file.
 */
@ConfigurationProperties("cratis.arc.forwarded-identity")
public final class ArcForwardedIdentityProperties {
    private boolean enabled;
    private String audience;
    private List<Key> keys = new ArrayList<>();
    private ClientCertificate clientCertificate = new ClientCertificate();
    private V2 v2 = new V2();

    /** Gets the client-certificate admission of the forwarding hop. */
    public ClientCertificate getClientCertificate() {
        return clientCertificate;
    }

    /** Sets the client-certificate admission of the forwarding hop. */
    public void setClientCertificate(ClientCertificate value) {
        if (value == null) {
            throw new IllegalArgumentException("forwarded-identity.client-certificate cannot be null.");
        }
        clientCertificate = value;
    }

    /** Gets the signed forwarded identity v2 (ES256) settings. */
    public V2 getV2() {
        return v2;
    }

    /** Sets the signed forwarded identity v2 (ES256) settings. */
    public void setV2(V2 value) {
        if (value == null) {
            throw new IllegalArgumentException("forwarded-identity.v2 cannot be null.");
        }
        v2 = value;
    }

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

    /**
     * Admission of the forwarding hop by its TLS client certificate. When required, forwarded identity is accepted only from
     * an immediate peer whose client certificate chains to an authority in the bundle, is valid now, allows client
     * authentication and names one of the allowed DNS names. Signed forwarded identity v2 always requires it.
     */
    public static final class ClientCertificate {
        private boolean required;
        private String trustedCertificateAuthoritiesPath;
        private List<String> allowedDnsNames = new ArrayList<>();
        private Duration reloadInterval = Duration.ofMinutes(1);

        /** Gets whether forwarded identity requires an admitted hop; defaults to false. */
        public boolean isRequired() {
            return required;
        }

        /** Sets whether forwarded identity requires an admitted hop. */
        public void setRequired(boolean value) {
            required = value;
        }

        /** Gets the path of the PEM bundle of trusted certificate authorities, at most 1 MiB, reloaded when it changes. */
        public String getTrustedCertificateAuthoritiesPath() {
            return trustedCertificateAuthoritiesPath;
        }

        /** Sets the path of the PEM bundle of trusted certificate authorities. */
        public void setTrustedCertificateAuthoritiesPath(String value) {
            trustedCertificateAuthoritiesPath = value;
        }

        /** Gets the DNS names a hop's certificate may carry as a subject alternative name; wildcards are not allowed. */
        public List<String> getAllowedDnsNames() {
            return allowedDnsNames;
        }

        /** Sets the DNS names a hop's certificate may carry as a subject alternative name. */
        public void setAllowedDnsNames(List<String> value) {
            if (value == null) {
                throw new IllegalArgumentException("forwarded-identity.client-certificate.allowed-dns-names cannot be null.");
            }
            allowedDnsNames = new ArrayList<>(value);
        }

        /** Gets how often the bundle is checked for changes; defaults to one minute, at least five seconds. */
        public Duration getReloadInterval() {
            return reloadInterval;
        }

        /** Sets how often the bundle is checked for changes. */
        public void setReloadInterval(Duration value) {
            if (value == null || value.compareTo(Duration.ofSeconds(5)) < 0) {
                throw new IllegalArgumentException("forwarded-identity.client-certificate.reload-interval must be at least 5 seconds.");
            }
            reloadInterval = value;
        }
    }

    /**
     * The AuthProxy signed forwarded identity v2: an ES256 envelope verified with P-256 public keys, for one receiving
     * resource. Off by default.
     */
    public static final class V2 {
        private boolean enabled;
        private String audience;
        private String realmIssuer;
        private List<PublicKey> keys = new ArrayList<>();
        private boolean processLocalNonceStore;

        /** Gets whether Arc verifies signed forwarded identity v2; defaults to false. */
        public boolean isEnabled() {
            return enabled;
        }

        /** Sets whether Arc verifies signed forwarded identity v2. */
        public void setEnabled(boolean value) {
            enabled = value;
        }

        /** Gets the catalog audience of this resource, a slug such as {@code example-api}, never the resource URL. */
        public String getAudience() {
            return audience;
        }

        /** Sets the catalog audience of this resource. */
        public void setAudience(String value) {
            audience = value;
        }

        /** Gets the trusted realm issuer that scopes a person's subject; it must equal {@code x-cratis-issuer} exactly. */
        public String getRealmIssuer() {
            return realmIssuer;
        }

        /** Sets the trusted realm issuer. */
        public void setRealmIssuer(String value) {
            realmIssuer = value;
        }

        /** Gets the P-256 public keys; one or more, with distinct key identifiers. */
        public List<PublicKey> getKeys() {
            return keys;
        }

        /** Sets the P-256 public keys. */
        public void setKeys(List<PublicKey> value) {
            if (value == null) {
                throw new IllegalArgumentException("forwarded-identity.v2.keys cannot be null.");
            }
            keys = new ArrayList<>(value);
        }

        /**
         * Gets whether to use the process-local nonce store when the application registers no
         * {@code ForwardedIdentityNonceStore}; a single-process and development choice, defaults to false.
         */
        public boolean isProcessLocalNonceStore() {
            return processLocalNonceStore;
        }

        /** Sets whether to use the process-local nonce store. */
        public void setProcessLocalNonceStore(boolean value) {
            processLocalNonceStore = value;
        }
    }

    /** One v2 verification key: its identifier and a P-256 public key in PEM. */
    public static final class PublicKey {
        private String keyId;
        private String publicKeyPem;

        /** Gets the case-sensitive key identifier, matching {@code [A-Za-z0-9_-]{1,64}}. */
        public String getKeyId() {
            return keyId;
        }

        /** Sets the key identifier. */
        public void setKeyId(String value) {
            keyId = value;
        }

        /** Gets the P-256 public key in PEM ({@code -----BEGIN PUBLIC KEY-----}); a private key is refused. */
        public String getPublicKeyPem() {
            return publicKeyPem;
        }

        /** Sets the public key in PEM. */
        public void setPublicKeyPem(String value) {
            publicKeyPem = value;
        }
    }
}
