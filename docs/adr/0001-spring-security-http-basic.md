# ADR 0001: Spring Security with HTTP Basic for the REST API

- Status: Proposed
- ARB ticket: TO BE CREATED
- Date: 2026-12-17

## Context

Snowman had no authentication layer. `web.xml` registered only the Spring `DispatcherServlet`, so every route in
`UserRestEndpoint`, `EmployeeRestEndpoint`, `ClientRestEndpoint`, `ProjectRestEndpoint` and the management
endpoints ran for anonymous callers (CWE-306 / CWE-862). Any caller that could reach port 8090 could, for example,
delete every user with `DELETE /user/{id}/delete`.

## Decision

- Add Spring Security 4.2.20.RELEASE (`spring-security-web`, `spring-security-config`), the line compatible with
  Spring 4.3 and the Java 7 target.
- Register `DelegatingFilterProxy` (`springSecurityFilterChain`) on `/*` in `web.xml`. It resolves the
  DispatcherServlet's context (`contextAttribute`), since the app has no root context.
- Configure `META-INF/application-context-security.xml`: stateless HTTP Basic, MVC request matchers,
  deny by default. `GET /health` is public; reads need any authenticated user; create/update/delete,
  every non-GET request and `/cache/**` need `ROLE_ADMIN`; anything else is denied.
- Add `@PreAuthorize("hasRole('ADMIN')")` on every mutating handler as a second check that does not depend on
  URL matching.
- Users come from a properties file of BCrypt hashes (`snowman.security.users.file`). None ship by default, so a
  new install fails closed.
- CSRF protection is disabled because the API is stateless (no session, no cookies).

## Consequences

- Existing clients must send HTTP Basic credentials. Operators must provision a users file before deploying.
- Credentials travel in every request; Jetty listens on plain HTTP, so TLS must terminate in front of the app
  (internal network only today).
- The in-memory user store is a stopgap. Moving to the corporate identity provider (LDAP/OIDC) and hashing
  passwords in the `user` table are follow-ups.
