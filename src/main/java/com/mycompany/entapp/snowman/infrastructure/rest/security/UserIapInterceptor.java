package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

public class UserIapInterceptor implements HandlerInterceptor {

    public static final String CALLER_ATTRIBUTE = "snowman.iapCaller";
    private static final String IAP_ASSERTION = "X-Goog-IAP-JWT-Assertion";

    private final IapIdentity identity;

    public UserIapInterceptor(IapIdentity identity) {
        this.identity = identity;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && UserRestEndpoint.class.isAssignableFrom(method.getBeanType())) {
            request.setAttribute(CALLER_ATTRIBUTE, identity.authenticate(request.getHeader(IAP_ASSERTION)));
        }
        return true;
    }
}
