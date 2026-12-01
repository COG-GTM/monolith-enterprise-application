package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.transport.DefaultTransportListener;
import org.apache.activemq.util.URISupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

public final class BrokerConnectionFactory {

    private static final Logger LOG = LoggerFactory.getLogger(BrokerConnectionFactory.class);
    private static final Set<String> TLS_SCHEMES = Set.of("ssl", "https");
    private static final Set<String> LOOPBACK_SCHEMES = Set.of("tcp", "nio", "nio+ssl", "http");

    private BrokerConnectionFactory() {
    }

    public static ActiveMQConnectionFactory create(String brokerUrl, String username, String password) {
        if (!username.isEmpty() || !password.isEmpty()) {
            try {
                brokerUrl = secureBrokerUrl(new URI(brokerUrl)).toString();
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Invalid JMS broker URL");
            }
        }
        ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(username.isEmpty() ? null : username,
            password.isEmpty() ? null : password, brokerUrl);
        factory.setTransportListener(new DefaultTransportListener() {
            @Override
            public void transportInterupted() {
                LOG.warn("activemq_transport_interrupted");
            }

            @Override
            public void transportResumed() {
                LOG.info("activemq_transport_resumed");
            }
        });
        return factory;
    }

    private static URI secureBrokerUrl(URI url) throws URISyntaxException {
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
        if ("failover".equals(scheme)) {
            var failover = URISupport.parseComposite(url);
            URI[] components = failover.getComponents();
            if (components.length == 0 || failover.getParameters().containsKey("updateURIsURL")) {
                throw new IllegalArgumentException("Credentialed JMS failover requires a fixed endpoint list");
            }
            var endpoints = new StringJoiner(",", "failover:(", ")");
            for (URI component : components) {
                endpoints.add(secureBrokerUrl(component).toASCIIString());
            }
            var parameters = new HashMap<>(failover.getParameters());
            parameters.put("updateURIsSupported", "false");
            parameters.put("reconnectSupported", "false");
            return new URI(endpoints + "?" + URISupport.createQueryString(parameters));
        }
        if (url.getHost() != null && (TLS_SCHEMES.contains(scheme)
                || (LOOPBACK_SCHEMES.contains(scheme) && isLoopback(url.getHost())))) {
            return url;
        }
        throw new IllegalArgumentException("JMS credentials require ssl:// or https:// for a remote broker");
    }

    private static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        if ("localhost".equalsIgnoreCase(host) || "localhost.".equalsIgnoreCase(host)) {
            return true;
        }
        if (host.startsWith("[") || host.matches("127(?:\\.[0-9]{1,3}){3}")) {
            try {
                return InetAddress.getByName(host).isLoopbackAddress();
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return false;
    }
}
