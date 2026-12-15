/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.tracing;

import datadog.trace.api.GlobalTracer;
import datadog.trace.api.interceptor.MutableSpan;
import datadog.trace.api.interceptor.TraceInterceptor;

import java.util.Collection;

/**
 * Replaces exception messages in Datadog error spans, which can echo submitted values such as passwords,
 * while keeping the exception type and stack frames. Set SNOWMAN_TRACE_KEEP_ERROR_MESSAGES=true to keep them.
 */
public class ErrorMessageScrubber implements TraceInterceptor {

    static final String KEEP_ERROR_MESSAGES_ENV = "SNOWMAN_TRACE_KEEP_ERROR_MESSAGES";

    private static final String ERROR_MESSAGE_TAG = "error.message";
    private static final String ERROR_STACK_TAG = "error.stack";
    // Error Tracking only builds issues from error spans that carry a message
    static final String REDACTED_MESSAGE = "[redacted]";
    private static final String[] NESTED_EXCEPTION_PREFIXES = {"Caused by: ", "Suppressed: "};

    public static void register() {
        if (!Boolean.parseBoolean(System.getenv(KEEP_ERROR_MESSAGES_ENV))) {
            GlobalTracer.get().addTraceInterceptor(new ErrorMessageScrubber());
        }
    }

    @Override
    public Collection<? extends MutableSpan> onTraceComplete(Collection<? extends MutableSpan> trace) {
        for (MutableSpan span : trace) {
            if (span.getTag(ERROR_MESSAGE_TAG) != null) {
                span.setTag(ERROR_MESSAGE_TAG, REDACTED_MESSAGE);
            }
            Object stack = span.getTag(ERROR_STACK_TAG);
            if (stack != null) {
                span.setTag(ERROR_STACK_TAG, scrubStack(stack.toString()));
            }
        }
        return trace;
    }

    @Override
    public int priority() {
        return 1000;
    }

    /**
     * Keeps "at ..." frames and exception class names; drops every message, including multi-line ones.
     */
    static String scrubStack(String stack) {
        String[] lines = stack.split("\r?\n");
        StringBuilder scrubbed = new StringBuilder(stripMessage(lines[0], 0));
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("at ") || trimmed.startsWith("... ")) {
                scrubbed.append('\n').append(line);
                continue;
            }
            for (String prefix : NESTED_EXCEPTION_PREFIXES) {
                if (trimmed.startsWith(prefix)) {
                    scrubbed.append('\n').append(stripMessage(line, line.indexOf(prefix) + prefix.length()));
                    break;
                }
            }
        }
        return scrubbed.toString();
    }

    private static String stripMessage(String exceptionLine, int classNameStart) {
        int messageStart = exceptionLine.indexOf(": ", classNameStart);
        return messageStart < 0 ? exceptionLine : exceptionLine.substring(0, messageStart);
    }
}
