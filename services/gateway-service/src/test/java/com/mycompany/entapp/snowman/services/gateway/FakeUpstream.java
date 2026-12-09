package com.mycompany.entapp.snowman.services.gateway;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

final class FakeUpstream {
    record Received(String method, String path, String query, Headers headers, String body, byte[] rawBody) {
        String header(String name) {
            return headers.getFirst(name);
        }
    }

    record Reply(int status, Map<String, String> headers, String body) {
    }

    final List<Received> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    FakeUpstream(Function<Received, Reply> responder) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", exchange -> {
            var uri = exchange.getRequestURI();
            var raw = exchange.getRequestBody().readAllBytes();
            var received = new Received(exchange.getRequestMethod(), uri.getRawPath(), uri.getRawQuery(),
                    new Headers(exchange.getRequestHeaders()), new String(raw, StandardCharsets.UTF_8), raw);
            requests.add(received);
            var reply = responder.apply(received);
            reply.headers().forEach(exchange.getResponseHeaders()::set);
            var body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
    }

    URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }
}
