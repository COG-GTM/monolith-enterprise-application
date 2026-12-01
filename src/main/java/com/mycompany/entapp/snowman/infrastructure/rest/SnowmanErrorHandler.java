package com.mycompany.entapp.snowman.infrastructure.rest;

import org.eclipse.jetty.server.handler.ErrorHandler;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.Writer;

public final class SnowmanErrorHandler extends ErrorHandler {
    @Override
    protected void writeErrorPage(HttpServletRequest request, Writer writer, int code, String message,
                                  boolean showStacks) throws IOException {
        writer.write("<html><body>Request failed (HTTP " + code + ").</body></html>");
    }
}
