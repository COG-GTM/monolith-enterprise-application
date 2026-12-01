package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.util.URISupport;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;

public final class BrokerConnectionFactory {

    private BrokerConnectionFactory() {
    }

    public static ActiveMQConnectionFactory create(String brokerUrl, String username, String password) {
        if (!username.isEmpty() || !password.isEmpty()) {
            try {
                rejectRemoteTcp(new URI(brokerUrl));
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Invalid JMS broker URL");
            }
        }
        return new ActiveMQConnectionFactory(username.isEmpty() ? null : username,
            password.isEmpty() ? null : password, brokerUrl);
    }

    private static void rejectRemoteTcp(URI url) throws URISyntaxException {
        if ("tcp".equalsIgnoreCase(url.getScheme()) && !isLoopback(url.getHost())) {
            throw new IllegalArgumentException("JMS credentials require ssl:// for a remote TCP broker");
        }
        if (URISupport.isCompositeURI(url) || "failover".equalsIgnoreCase(url.getScheme())) {
            for (URI component : URISupport.parseComposite(url).getComponents()) {
                rejectRemoteTcp(component);
            }
        }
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
