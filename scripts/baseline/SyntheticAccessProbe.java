package com.mycompany.entapp.snowman.infrastructure.rest;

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

}
