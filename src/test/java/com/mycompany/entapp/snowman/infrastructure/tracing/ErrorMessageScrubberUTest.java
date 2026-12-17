/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.tracing;

import datadog.trace.api.interceptor.MutableSpan;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ErrorMessageScrubberUTest {

    private static final String STACK = "org.springframework.validation.BindException: Field error in object 'userResource'"
            + " on field 'password': rejected value [hunter2]\n"
            + "second line of the message: jane@example.com\n"
            + "\tat com.example.Foo.bar(Foo.java:10)\n"
            + "\tat com.example.Foo.baz(Foo.java:20)\n"
            + "Caused by: java.lang.IllegalArgumentException: bad value hunter2\n"
            + "\t... 2 more\n"
            + "\tSuppressed: java.lang.IllegalStateException: also hunter2\n"
            + "\t\tat com.example.Foo.qux(Foo.java:30)";

    @Test
    public void removesErrorMessageAndMessagesInStack() {
        Map<String, Object> tags = new HashMap<>();
        tags.put("error.message", "rejected value [hunter2]");
        tags.put("error.type", "org.springframework.validation.BindException");
        tags.put("error.stack", STACK);

        new ErrorMessageScrubber().onTraceComplete(Collections.singletonList(spanWithTags(tags)));

        assertEquals(ErrorMessageScrubber.REDACTED_MESSAGE, tags.get("error.message"));
        assertEquals("org.springframework.validation.BindException", tags.get("error.type"));
        assertEquals("org.springframework.validation.BindException\n"
                + "\tat com.example.Foo.bar(Foo.java:10)\n"
                + "\tat com.example.Foo.baz(Foo.java:20)\n"
                + "Caused by: java.lang.IllegalArgumentException\n"
                + "\t... 2 more\n"
                + "\tSuppressed: java.lang.IllegalStateException\n"
                + "\t\tat com.example.Foo.qux(Foo.java:30)", tags.get("error.stack"));
    }

    @Test
    public void leavesSpansWithoutErrorsUntouched() {
        Map<String, Object> tags = new HashMap<>();
        tags.put("http.url", "http://localhost:8090/user/1");

        new ErrorMessageScrubber().onTraceComplete(Collections.singletonList(spanWithTags(tags)));

        assertEquals(Collections.<String, Object>singletonMap("http.url", "http://localhost:8090/user/1"), tags);
        assertNull(tags.get("error.stack"));
    }

    @Test
    public void keepsExceptionWithoutMessage() {
        assertEquals("java.lang.NullPointerException\n\tat com.example.Foo.bar(Foo.java:10)",
                ErrorMessageScrubber.scrubStack("java.lang.NullPointerException\n\tat com.example.Foo.bar(Foo.java:10)", null));
    }

    @Test
    public void dropsMessageLinesThatLookLikeStackMetadata() {
        String message = "Can't update an unknown project Project[projectTitle=Launch\n\tat private.plan(Q3.java:1)\n"
                + "Caused by: java.lang.Secret: roadmap]";
        String stack = "java.lang.RuntimeException: " + message + "\n"
                + "\tat com.example.Foo.bar(Foo.java:10)\n"
                + "Caused by: java.lang.IllegalStateException: title Launch\n"
                + "\tat private plan details\n"
                + "Caused by: notes about it\n"
                + "\tat java.base/java.lang.Integer.parseInt(Integer.java:580)\n"
                + "\t... 1 more";

        assertEquals("java.lang.RuntimeException\n"
                + "\tat com.example.Foo.bar(Foo.java:10)\n"
                + "Caused by: java.lang.IllegalStateException\n"
                + "\tat java.base/java.lang.Integer.parseInt(Integer.java:580)\n"
                + "\t... 1 more", ErrorMessageScrubber.scrubStack(stack, message));
    }

    private static MutableSpan spanWithTags(final Map<String, Object> tags) {
        return (MutableSpan) Proxy.newProxyInstance(MutableSpan.class.getClassLoader(), new Class<?>[]{MutableSpan.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if (method.getName().equals("getTag")) {
                            return tags.get((String) args[0]);
                        }
                        if (method.getName().equals("setTag")) {
                            if (args[1] == null) {
                                tags.remove((String) args[0]);
                            } else {
                                tags.put((String) args[0], args[1]);
                            }
                            return proxy;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    }
                });
    }
}
