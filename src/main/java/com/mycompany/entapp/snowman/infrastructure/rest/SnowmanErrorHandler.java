package com.mycompany.entapp.snowman.infrastructure.rest;

import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.handler.ErrorHandler;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;

public final class SnowmanErrorHandler extends ErrorHandler {
    @Override
    protected void writeErrorHtml(Request request, Writer writer, Charset charset, int code,
                                  String message, Throwable cause, boolean showStacks) throws IOException {
        writer.write("<html><body>Request failed (HTTP " + code + ").</body></html>");
    }

    @Override
    protected void writeErrorPlain(Request request, PrintWriter writer, int code,
                                   String message, Throwable cause, boolean showStacks) {
        writer.write("Request failed (HTTP " + code + ").");
    }

    @Override
    protected void writeErrorJson(Request request, PrintWriter writer, int code,
                                  String message, Throwable cause, boolean showStacks) {
        writer.write("{\"status\":" + code + ",\"message\":\"Request failed\"}");
    }

    @Override
    public ByteBuffer badMessageError(int status, String reason, HttpFields.Mutable fields) {
        return super.badMessageError(status, "Request failed", fields);
    }
}
