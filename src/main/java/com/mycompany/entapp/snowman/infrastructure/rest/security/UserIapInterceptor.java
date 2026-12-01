package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.EmployeeRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ProjectRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;

public class UserIapInterceptor implements HandlerInterceptor {

    public static final String CALLER_ATTRIBUTE = "snowman.iapCaller";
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
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        try {
            authorize(request, response, method.getBeanType());
            return true;
        } catch (ResponseStatusException e) {
            response.setStatus(e.getStatusCode().value());
            return false;
        }
    }

    private void authorize(HttpServletRequest request, HttpServletResponse response, Class<?> controller) {
        String assertion = request.getHeader(CloudRunIapFilter.ASSERTION_HEADER);
        var verifiedCaller = CloudRunIapFilter.verifiedCaller(request);
        boolean postOrDelete = HttpMethod.POST.matches(request.getMethod()) || HttpMethod.DELETE.matches(request.getMethod());
        boolean write = postOrDelete || HttpMethod.PUT.matches(request.getMethod()) || HttpMethod.PATCH.matches(request.getMethod());
        if (UserRestEndpoint.class.isAssignableFrom(controller)) {
            CloudRunIapFilter.preventCaching(response);
            boolean legacyUserWrite = !ownershipEnforced && assertion == null && postOrDelete;
            request.setAttribute(CALLER_ATTRIBUTE, legacyUserWrite
                ? LEGACY_DC_ACCESS : verifiedCaller != null ? verifiedCaller : identity.authenticate(assertion));
        } else if (ClientRestEndpoint.class.isAssignableFrom(controller)) {
            CloudRunIapFilter.preventCaching(response);
            if (verifiedCaller == null && (write || assertion != null)) {
                verifiedCaller = identity.authenticate(assertion);
            }
            if (!write && verifiedCaller != null) {
                request.setAttribute(CALLER_ATTRIBUTE, verifiedCaller);
            }
        } else if (EmployeeRestEndpoint.class.isAssignableFrom(controller)
                || (write && ProjectRestEndpoint.class.isAssignableFrom(controller))) {
            CloudRunIapFilter.preventCaching(response);
            if (verifiedCaller == null) {
                identity.authenticate(assertion);
            }
        }
    }
}
