package com.mycompany.entapp.snowman.infrastructure.rest;

import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.handler.ErrorHandler;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;

public final class SnowmanErrorHandler extends ErrorHandler {
    @Override
    protected void generateAcceptableResponse(Request baseRequest, HttpServletRequest request,
                                              HttpServletResponse response, int code, String message,
                                              String contentType) throws IOException {
        if ("application/json".equals(contentType) || "text/json".equals(contentType)
            || "text/plain".equals(contentType)) {
            response.setContentType(contentType);
            response.setCharacterEncoding("UTF-8");
            String body = "text/plain".equals(contentType)
                ? "Request failed (HTTP " + code + ")."
                : "{\"status\":" + code + ",\"message\":\"Request failed\"}";
            response.getWriter().write(body);
            response.flushBuffer();
            return;
        }
        super.generateAcceptableResponse(baseRequest, request, response, code, "Request failed", contentType);
    }

    @Override
    protected void writeErrorPage(HttpServletRequest request, Writer writer, int code, String message,
                                  boolean showStacks) throws IOException {
        writer.write("<html><body>Request failed (HTTP " + code + ").</body></html>");
    }

    @Override
    public ByteBuffer badMessageError(int status, String reason, HttpFields fields) {
        return super.badMessageError(status, "Request failed", fields);
    }
}
