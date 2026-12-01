package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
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
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

public final class BrokerConnectionFactory {

    private static final Logger LOG = LoggerFactory.getLogger(BrokerConnectionFactory.class);
    private static final Set<String> LOOPBACK_SCHEMES = Set.of("tcp", "nio", "nio+ssl", "http");

    private BrokerConnectionFactory() {
    }

    public static ActiveMQConnectionFactory create(String brokerUrl, String username, String password) {
        try {
            URI url = new URI(brokerUrl);
            rejectUrlCredentials(url);
            if (!username.isEmpty() || !password.isEmpty()) {
                brokerUrl = secureBrokerUrl(url).toString();
            }
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid JMS broker URL");
        }
        ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(username.isEmpty() ? null : username,
            password.isEmpty() ? null : password, brokerUrl);
        factory.setTrustedPackages(List.of(ProjectDTO.class.getPackageName(), "java.util", "java.sql"));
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

    private static void rejectUrlCredentials(URI url) throws URISyntaxException {
        var composite = URISupport.isCompositeURI(url) || "failover".equalsIgnoreCase(url.getScheme())
            ? URISupport.parseComposite(url) : null;
        var parameters = composite == null ? URISupport.parseParameters(url) : composite.getParameters();
        if (url.getRawUserInfo() != null || parameters.keySet().stream()
                .anyMatch(key -> "jms.userName".equalsIgnoreCase(key) || "jms.password".equalsIgnoreCase(key))) {
            throw new IllegalArgumentException("Do not put credentials in JMS_BROKER_URL; use JMS_USERNAME and JMS_PASSWORD");
        }
        if (composite != null) {
            for (URI endpoint : composite.getComponents()) {
                rejectUrlCredentials(endpoint);
            }
        }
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
        if (url.getHost() != null && ("ssl".equals(scheme)
                || (LOOPBACK_SCHEMES.contains(scheme) && isLoopback(url.getHost())))) {
            return url;
        }
        throw new IllegalArgumentException("JMS credentials require ssl:// for a remote broker");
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
