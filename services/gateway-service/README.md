# Gateway service

Edge entry point for the strangler-fig migration
([ADR 0007](../../docs/adr/0007-edge-gateway-default-to-monolith.md)). Every
request is proxied to the monolith unless an enabled service route matches.

## Configuration

| Property (environment variable) | Default | Meaning |
| --- | --- | --- |
| `snowman.gateway.monolith-uri` (`MONOLITH_URI`) | `http://localhost:8090` | Default upstream and authorization authority. |
| `snowman.gateway.routes.app-info.enabled` (`APP_INFO_ROUTE_ENABLED`) | `false` | Send `GET /app/info` to AppInfo. |
| `snowman.gateway.routes.app-info.uri` (`APP_INFO_URI`) | `http://localhost:8091` | AppInfo upstream. |
| `snowman.gateway.auth-check-timeout` | `5s` | Monolith authorization call timeout; failures return 503. |
| `server.port` (`PORT`) / `management.server.port` (`MANAGEMENT_PORT`) | `8080` / `8081` | Traffic / actuator health. |

A service route matches one literal path for `GET` only. Before proxying, the
gateway replays the caller's `Authorization` header as `GET
<auth-check-path>` on the monolith and proxies only on 2xx; 401, 403 and 406
(authorized, but the `Accept` header cannot be met) are relayed unchanged and
anything else returns 503. `Authorization` is removed
before the request reaches the service.

## Build and smoke

```sh
mvn -f services/pom.xml -pl gateway-service -am clean verify
bash scripts/compose-build-images.sh local
bash scripts/compose-smoke.sh local
```
