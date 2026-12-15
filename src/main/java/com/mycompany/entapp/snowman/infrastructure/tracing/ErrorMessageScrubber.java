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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final Pattern FRAME =
            Pattern.compile("\\s*at [\\w$./<>@-]+\\((?:[\\w$.-]+(?::\\d+)?|Native Method|Unknown Source)\\)");
    private static final Pattern OMITTED_FRAMES = Pattern.compile("\\s*\\.\\.\\. \\d+ (?:more|common frames omitted)");
    private static final Pattern NESTED_EXCEPTION =
            Pattern.compile("(\\s*(?:Caused by|Suppressed): [\\w$]+(?:\\.[\\w$]+)+)(?:: .*)?");

    public static void register() {
        if (!Boolean.parseBoolean(System.getenv(KEEP_ERROR_MESSAGES_ENV))) {
            GlobalTracer.get().addTraceInterceptor(new ErrorMessageScrubber());
        }
    }

    @Override
    public Collection<? extends MutableSpan> onTraceComplete(Collection<? extends MutableSpan> trace) {
        for (MutableSpan span : trace) {
            Object message = span.getTag(ERROR_MESSAGE_TAG);
            if (message != null) {
                span.setTag(ERROR_MESSAGE_TAG, REDACTED_MESSAGE);
            }
            Object stack = span.getTag(ERROR_STACK_TAG);
            if (stack != null) {
                span.setTag(ERROR_STACK_TAG, scrubStack(stack.toString(), message == null ? null : message.toString()));
            }
        }
        return trace;
    }

    @Override
    public int priority() {
        return 1000;
    }

    /**
     * Keeps stack frames and exception class names; drops every message line, including multi-line ones.
     * The span's own message is cut out verbatim first, so its lines cannot pass for frames.
     */
    static String scrubStack(String stack, String message) {
        if (message != null && !message.isEmpty()) {
            int messageStart = stack.indexOf(": " + message);
            if (messageStart >= 0) {
                stack = stack.substring(0, messageStart) + stack.substring(messageStart + 2 + message.length());
            }
        }
        String[] lines = stack.split("\r?\n");
        int firstMessageStart = lines[0].indexOf(": ");
        StringBuilder scrubbed = new StringBuilder(firstMessageStart < 0 ? lines[0] : lines[0].substring(0, firstMessageStart));
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (FRAME.matcher(line).matches() || OMITTED_FRAMES.matcher(line).matches()) {
                scrubbed.append('\n').append(line);
                continue;
            }
            Matcher nestedException = NESTED_EXCEPTION.matcher(line);
            if (nestedException.matches()) {
                scrubbed.append('\n').append(nestedException.group(1));
            }
        }
        return scrubbed.toString();
    }
}
