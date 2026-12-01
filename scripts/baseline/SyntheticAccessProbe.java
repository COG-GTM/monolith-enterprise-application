package com.mycompany.entapp.snowman.infrastructure.rest;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.webapp.WebAppContext;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.io.IOException;
import java.util.Collections;

public final class SyntheticAccessProbe {
    public static final class LocalFilter implements Filter {
        private final SnowmanAccessFilter delegate = new SnowmanAccessFilter(
            token -> "local.synthetic.admin".equals(token) ? "1001" : null,
            Collections.emptySet(), Collections.singleton("1001"));

        @Override public void init(FilterConfig config) throws ServletException {
            delegate.init(config);
        }

        @Override public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException {
            delegate.doFilter(req, res, chain);
        }

        @Override public void destroy() {
            delegate.destroy();
        }
    }

    public static void main(String[] args) throws Exception {
        Server server = new Server(8090);
        WebAppContext app = new WebAppContext();
        app.setDescriptor(args[0]);
        app.setResourceBase(SyntheticAccessProbe.class.getClassLoader().getResource("webapp").toString());
        app.setContextPath("/");
        app.setParentLoaderPriority(true);
        app.setErrorHandler(new SnowmanErrorHandler());
        server.setErrorHandler(new SnowmanErrorHandler());
        server.setHandler(app);
        server.start();
        server.join();
    }
}
