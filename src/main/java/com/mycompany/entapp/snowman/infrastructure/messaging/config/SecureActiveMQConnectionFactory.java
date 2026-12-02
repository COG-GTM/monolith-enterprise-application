/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.config;

import org.apache.activemq.ActiveMQSslConnectionFactory;
import org.springframework.beans.factory.InitializingBean;

import javax.net.ssl.KeyManager;
import javax.net.ssl.TrustManager;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.Locale;

/**
 * ActiveMQ connection factory that refuses to start unless the broker connection is
 * TLS-encrypted and authenticated. Blank trust/key store settings fall back to the
 * JVM defaults (javax.net.ssl.*).
 */
public class SecureActiveMQConnectionFactory extends ActiveMQSslConnectionFactory implements InitializingBean {

    public SecureActiveMQConnectionFactory(String brokerURL) {
        super(requireTlsTransport(brokerURL));
    }

    @Override
    public void setBrokerURL(String brokerURL) {
        super.setBrokerURL(requireTlsTransport(brokerURL));
    }

    @Override
    public void afterPropertiesSet() {
        if (isBlank(getUserName()) || isBlank(getPassword())) {
            throw new IllegalStateException(
                    "JMS broker credentials are required: set JMS_USERNAME and JMS_PASSWORD");
        }
        if (trustStore != null && trustStorePassword == null) {
            throw new IllegalStateException("JMS_SSL_TRUSTSTORE_PASSWORD is required when JMS_SSL_TRUSTSTORE is set");
        }
        if (keyStore != null && keyStorePassword == null) {
            throw new IllegalStateException("JMS_SSL_KEYSTORE_PASSWORD is required when JMS_SSL_KEYSTORE is set");
        }
    }

    @Override
    public void setTrustStore(String trustStore) throws Exception {
        super.setTrustStore(blankToNull(trustStore));
    }

    @Override
    public void setTrustStorePassword(String trustStorePassword) {
        super.setTrustStorePassword(blankToNull(trustStorePassword));
    }

    @Override
    public void setKeyStore(String keyStore) throws Exception {
        super.setKeyStore(blankToNull(keyStore));
    }

    @Override
    public void setKeyStorePassword(String keyStorePassword) {
        super.setKeyStorePassword(blankToNull(keyStorePassword));
    }

    @Override
    protected TrustManager[] createTrustManager() throws Exception {
        return trustStore == null ? null : super.createTrustManager();
    }

    @Override
    protected KeyManager[] createKeyManager() throws Exception {
        return keyStore == null ? null : super.createKeyManager();
    }

    static String requireTlsTransport(String brokerURL) {
        String url = brokerURL == null ? "" : brokerURL.trim();
        String scheme = schemeOf(url);
        if (!"ssl".equals(scheme)) {
            throw new IllegalStateException("JMS broker URL must use the ssl:// transport (e.g. ssl://host:61617), got scheme: "
                    + (scheme.matches("[A-Za-z][A-Za-z0-9+.-]{0,15}") ? scheme : "<invalid>"));
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalStateException("JMS broker URL is not a valid URI");
        }
        String authority = uri.getRawAuthority();
        String path = uri.getRawPath();
        if ((authority != null && authority.contains("@")) || (path != null && path.contains("@"))
                || hasPasswordOption(uri.getRawQuery())) {
            throw new IllegalStateException("JMS broker URL must not contain credentials; use JMS_USERNAME and JMS_PASSWORD");
        }
        if (authority == null || (path != null && !path.isEmpty() && !"/".equals(path)) || uri.getRawFragment() != null) {
            throw new IllegalStateException("JMS broker URL must be ssl://host:port with no path or fragment");
        }
        return url;
    }

    private static boolean hasPasswordOption(String rawQuery) {
        if (rawQuery == null) {
            return false;
        }
        String query = rawQuery;
        try {
            for (int i = 0; query.contains("%"); i++) {
                String decoded = URLDecoder.decode(query, "UTF-8");
                if (decoded.equals(query)) {
                    break;
                }
                if (i == 4) {
                    return true;
                }
                query = decoded;
            }
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return true;
        }
        for (String option : query.split("[&;?]")) {
            if (option.split("=", 2)[0].toLowerCase(Locale.ROOT).contains("password")) {
                return true;
            }
        }
        return false;
    }

    private static String schemeOf(String url) {
        int colon = url.indexOf(':');
        return colon <= 0 ? "" : url.substring(0, colon);
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
