package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

public class UserIapInterceptor implements HandlerInterceptor {

    public static final String CALLER_ATTRIBUTE = "snowman.iapCaller";
    private static final String IAP_ASSERTION = "X-Goog-IAP-JWT-Assertion";
    private static final IapIdentity.Caller LEGACY_DC_ACCESS = new IapIdentity.Caller(null, true);

    private final IapIdentity identity;
    private final boolean ownershipEnforced;

    public UserIapInterceptor(IapIdentity identity) {
        this(identity, true);
    }

    UserIapInterceptor(IapIdentity identity, boolean ownershipEnforced) {
        this.identity = identity;
        this.ownershipEnforced = ownershipEnforced;
    }

    public static UserIapInterceptor fromEnvironment(IapIdentity identity) {
        return new UserIapInterceptor(identity, UserOwnership.fromEnvironment());
    }

    public static boolean isLegacyDcAccess(IapIdentity.Caller caller) {
        return caller == LEGACY_DC_ACCESS;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && UserRestEndpoint.class.isAssignableFrom(method.getBeanType())) {
            String assertion = request.getHeader(IAP_ASSERTION);
            boolean legacyWrite = !ownershipEnforced
                && assertion == null
                && (HttpMethod.POST.matches(request.getMethod()) || HttpMethod.DELETE.matches(request.getMethod()));
            request.setAttribute(CALLER_ATTRIBUTE, legacyWrite
                ? LEGACY_DC_ACCESS : identity.authenticate(assertion));
        }
        return true;
    }
}
