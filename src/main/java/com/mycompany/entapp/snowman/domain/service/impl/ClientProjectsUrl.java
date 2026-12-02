package com.mycompany.entapp.snowman.domain.service.impl;

import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

final class ClientProjectsUrl {
    private ClientProjectsUrl() {
    }

    public static void main(String[] args) throws IOException {
        try {
            validate(new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            System.exit(1);
        }
    }

    static void validate(String projectsUrl) {
        String error = "CLIENT_SYSTEM_PROJECTS_URL must be an absolute HTTPS URL or an HTTP URL on loopback";
        if (projectsUrl.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*\\{clientId\\}.*")) {
            throw new IllegalArgumentException("CLIENT_SYSTEM_PROJECTS_URL must not contain {clientId} in its authority");
        }
        URI uri;
        UriComponents template;
        try {
            template = UriComponentsBuilder.fromUriString(projectsUrl).build();
            uri = projectUri(projectsUrl, 1);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(error);
        }
        if (!containsClientId(template.getPath()) && !containsClientId(template.getQuery())) {
            throw new IllegalArgumentException(
                "CLIENT_SYSTEM_PROJECTS_URL must contain the {clientId} placeholder in its path or query");
        }
        if (uri.getHost() == null || uri.getPort() > 65535
                || !("https".equalsIgnoreCase(uri.getScheme())
                || ("http".equalsIgnoreCase(uri.getScheme()) && isLoopbackHost(uri.getHost())))) {
            throw new IllegalArgumentException(error);
        }
    }

    static URI projectUri(String projectsUrl, int clientId) {
        return URI.create(projectsUrl.replace("{clientId}", Integer.toString(clientId)));
    }

    private static boolean containsClientId(String component) {
        return component != null && component.contains("{clientId}");
    }

    private static boolean isLoopbackHost(String host) {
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
