package com.mycompany.entapp.snowman.infrastructure.rest.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

public class PasswordQueryFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (rejectQuery(request.getQueryString())) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        } else {
            chain.doFilter(request, response);
        }
    }

    private static boolean rejectQuery(String query) {
        if (query == null) {
            return false;
        }
        try {
            for (String parameter : query.split("[&;]")) {
                String key = URLDecoder.decode(parameter.split("=", 2)[0], StandardCharsets.UTF_8);
                if (isPasswordKey(key) || isDoubleEncodedPassword(key)) {
                    return true;
                }
            }
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean isDoubleEncodedPassword(String key) {
        try {
            return key.indexOf('%') >= 0 && isPasswordKey(URLDecoder.decode(key, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isPasswordKey(String key) {
        return "password".equalsIgnoreCase(key) || "password1".equalsIgnoreCase(key)
            || "password2".equalsIgnoreCase(key) || "password3".equalsIgnoreCase(key);
    }
}
