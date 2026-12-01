/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.architecture;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertTrue;

/**
 * Guards the modular monolith boundaries by scanning the sources of every module:
 * <ul>
 *     <li>snowman-domain must not depend on infrastructure or application code;</li>
 *     <li>snowman-infrastructure must not depend on application code;</li>
 *     <li>a bounded context may only use another context through its service interface
 *     (never its repository port, service implementation, DAO or repository adapter).</li>
 * </ul>
 */
public class ModuleBoundariesUTest {

    private static final String BASE_PACKAGE = "com.mycompany.entapp.snowman.";
    private static final List<String> CONTEXTS = Arrays.asList("employee", "client", "project", "user", "appinfo");
    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?(com\\.mycompany\\.entapp\\.snowman\\.[\\w.]+(?:\\.\\*)?)\\s*;", Pattern.MULTILINE);
    private static final Pattern PACKAGE = Pattern.compile("^package ([\\w.]+);", Pattern.MULTILINE);
    private static final Pattern CONTEXT_INTERNALS = Pattern.compile(
            "^(?:domain\\.(\\w+)\\.(?:repository|service\\.impl)|infrastructure\\.db\\.(?:dao|repository)\\.(\\w+))\\..*");

    private static final File ROOT = new File(System.getProperty("user.dir")).getParentFile();

    @Test
    public void domainModuleDoesNotDependOnOuterLayers() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source source : sources("snowman-domain")) {
            for (String imported : source.imports) {
                if (imported.startsWith(BASE_PACKAGE + "infrastructure.") || imported.startsWith(BASE_PACKAGE + "application.")) {
                    violations.add(source + " -> " + imported);
                }
            }
        }
        assertTrue("domain must not depend on infrastructure/application: " + violations, violations.isEmpty());
    }

    @Test
    public void infrastructureModuleDoesNotDependOnApplication() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source source : sources("snowman-infrastructure")) {
            for (String imported : source.imports) {
                if (imported.startsWith(BASE_PACKAGE + "application.")) {
                    violations.add(source + " -> " + imported);
                }
            }
        }
        assertTrue("infrastructure must not depend on application: " + violations, violations.isEmpty());
    }

    @Test
    public void boundedContextsOnlyTalkThroughServiceInterfaces() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Source> all = new ArrayList<>();
        all.addAll(sources("snowman-domain"));
        all.addAll(sources("snowman-infrastructure"));
        all.addAll(sources("snowman-app"));
        for (Source source : all) {
            for (String imported : source.imports) {
                Matcher matcher = CONTEXT_INTERNALS.matcher(imported.substring(BASE_PACKAGE.length()));
                if (!matcher.matches()) {
                    continue;
                }
                String target = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                if (CONTEXTS.contains(target) && !target.equals(source.context)) {
                    violations.add(source + " -> " + imported);
                }
            }
        }
        assertTrue("cross-context access must go through *Service interfaces: " + violations, violations.isEmpty());
    }

    private static List<Source> sources(String module) throws IOException {
        List<Source> result = new ArrayList<>();
        for (String dir : Arrays.asList("src/main/java", "src/test/java")) {
            collect(new File(new File(ROOT, module), dir), result);
        }
        assertTrue("no sources found for " + module + " under " + ROOT, !result.isEmpty() || "snowman-app".equals(module));
        return result;
    }

    private static void collect(File file, List<Source> result) throws IOException {
        File[] children = file.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collect(child, result);
            } else if (child.getName().endsWith(".java")) {
                result.add(new Source(child));
            }
        }
    }

    private static final class Source {
        private final String name;
        private final String context;
        private final List<String> imports = new ArrayList<>();

        private Source(File file) throws IOException {
            String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            Matcher packageMatcher = PACKAGE.matcher(content);
            String pkg = packageMatcher.find() ? packageMatcher.group(1) : "";
            this.name = pkg + "." + file.getName();
            String ctx = null;
            for (String segment : pkg.split("\\.")) {
                if (CONTEXTS.contains(segment)) {
                    ctx = segment;
                }
            }
            this.context = ctx;
            Matcher importMatcher = IMPORT.matcher(content);
            while (importMatcher.find()) {
                imports.add(importMatcher.group(1));
            }
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
