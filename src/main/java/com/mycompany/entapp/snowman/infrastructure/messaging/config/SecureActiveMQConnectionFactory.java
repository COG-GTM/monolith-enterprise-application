/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.config;

import org.apache.activemq.ActiveMQSslConnectionFactory;
import org.springframework.beans.factory.InitializingBean;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * ActiveMQ connection factory that refuses to start unless the broker connection is
 * TLS-encrypted and authenticated. Blank trust/key store settings fall back to the
 * JVM defaults (javax.net.ssl.*).
 */
public class SecureActiveMQConnectionFactory extends ActiveMQSslConnectionFactory implements InitializingBean {

    private static final Set<String> TLS_SCHEMES = new HashSet<>(Arrays.asList(
            "ssl", "nio+ssl", "auto+ssl", "auto+nio+ssl"));

    private static final Set<String> COMPOSITE_SCHEMES = new HashSet<>(Arrays.asList(
            "failover", "static"));

    public SecureActiveMQConnectionFactory(String brokerURL) {
        super(brokerURL);
    }

    @Override
    public void afterPropertiesSet() {
        requireTlsTransport(getBrokerURL());
        if (isBlank(getUserName()) || isBlank(getPassword())) {
            throw new IllegalStateException(
                    "JMS broker credentials are required: set JMS_USERNAME and JMS_PASSWORD");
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

    static void requireTlsTransport(String brokerURL) {
        if (isBlank(brokerURL)) {
            throw insecure("");
        }
        String url = brokerURL.trim();
        String scheme = schemeOf(url);
        if (COMPOSITE_SCHEMES.contains(scheme)) {
            String nested = url.substring(scheme.length() + 1);
            if (nested.startsWith("//")) {
                nested = nested.substring(2);
            }
            String options = "";
            if (nested.startsWith("(")) {
                int close = nested.lastIndexOf(')');
                if (close < 0) {
                    throw insecure(brokerURL);
                }
                options = nested.substring(close + 1);
                nested = nested.substring(1, close);
            } else {
                int query = nested.indexOf('?');
                if (query >= 0) {
                    options = nested.substring(query);
                    nested = nested.substring(0, query);
                }
            }
            if (isBlank(nested)) {
                throw insecure(brokerURL);
            }
            for (String member : nested.split(",")) {
                requireTlsTransport(member);
            }
            if ("failover".equals(scheme) && !disablesBrokerUriUpdates(options)) {
                throw new IllegalStateException("failover JMS broker URL must set updateURIsSupported=false"
                        + " so the broker cannot redirect the client to a non-TLS address");
            }
            return;
        }
        if (!TLS_SCHEMES.contains(scheme)) {
            throw insecure(brokerURL);
        }
    }

    private static boolean disablesBrokerUriUpdates(String options) {
        String query = options.startsWith("?") ? options.substring(1) : options;
        for (String param : query.split("&")) {
            String[] kv = param.split("=", 2);
            if (kv.length == 2 && "updateURIsSupported".equalsIgnoreCase(kv[0].trim())
                    && "false".equalsIgnoreCase(kv[1].trim())) {
                return true;
            }
        }
        return false;
    }

    private static String schemeOf(String url) {
        try {
            String scheme = new URI(url).getScheme();
            return scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
        } catch (URISyntaxException e) {
            int colon = url.indexOf(':');
            return colon <= 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
        }
    }

    private static IllegalStateException insecure(String brokerURL) {
        return new IllegalStateException("JMS broker URL must use a TLS transport (e.g. ssl://host:61617), got: "
                + brokerURL.replaceAll("//[^/@]*@", "//***@"));
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
