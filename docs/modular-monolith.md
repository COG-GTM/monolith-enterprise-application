# Snowman modular monolith

Snowman is still **one deployable** (`snowman-app/target/Snowman.jar`) and **one MySQL schema**.
This document describes how the code and the Liquibase changelogs are split into modules and bounded contexts.

## Maven modules

| Module | Contents | Depends on |
|---|---|---|
| `snowman-domain` | entities, service interfaces + implementations, repository ports, domain events | – |
| `snowman-infrastructure` | REST endpoints/mappers/resources, Hibernate/JDBC DAOs, repository adapters, JMS adapters, cache adapter | `snowman-domain` |
| `snowman-app` | `EnterpriseApplication` (embedded Jetty), `application/` services, management endpoints, Quartz job, Spring XML, Liquibase changelogs, Maven Shade (Uber Jar) | `snowman-domain`, `snowman-infrastructure` |

`infrastructure/management` and `infrastructure/scheduling` live in `snowman-app` (same package names) because they drive
`application/` services; moving them into `snowman-infrastructure` would create a module cycle.

`ModuleBoundariesUTest` (in `snowman-app`) fails the build if:
- `snowman-domain` imports infrastructure or application code;
- `snowman-infrastructure` imports application code;
- a bounded context imports another context's repository port, service implementation, DAO or repository adapter.

## Bounded contexts

| Context | Entities | Public API | Tables |
|---|---|---|---|
| employee | `Employee`, `EmployeeRole`, `EmployeeProject` (+ `EmployeeProjectId`, `EmployeeProjectV2`) | `EmployeeService` | `employee`, `employee_role`, `employee_project` |
| client | `Client` | `ClientService` | `client` |
| project | `Project` | `ProjectService` | `project` |
| user | `User` | `UserService` | `user` |
| appinfo | `AppInfo` | `ApplicationInfoService` | `app_info` |

Package layout:
- domain: `com.mycompany.entapp.snowman.domain.<context>.{model,repository,service,service.impl,event}`
- infrastructure: `com.mycompany.entapp.snowman.infrastructure.<layer>.<context>` (`db.dao`, `db.repository`, `rest.endpoint`, `rest.mappers`, `rest.resources`, `messaging.converter`). The JMS DTOs (`ClientDTO`, `EmployeeDTO`, `ProjectDTO`) stay in `infrastructure.messaging.dto`: they travel as Java-serialized `ObjectMessage`s, so their fully qualified class names are part of the contract with the Invoice/Payroll consumers.
- shared kernel: `domain.exception`, `domain.event`

## Cross-context relations

FKs are intentionally kept. The relations below are the coupling that must be cut before any context could be extracted.

| Relation | Kind | Where | DB constraint |
|---|---|---|---|
| project → client | `Project.client` (`@ManyToOne`, `project.client_id`) and inverse `Client.projects` | JPA model | FK `project.client_id → client.id ON DELETE CASCADE` |
| employee ↔ project | `EmployeeProject` join entity (`employee_project.employee_id`, `employee_project.project_id`) and inverse `Project.employeeProjects` | JPA model | composite PK only, no FK declared |
| client → project | `ClientServiceImpl` builds `Project` objects from the external Client System response | domain service | – |
| client → project | `ClientResource` embeds `ProjectResource` (`ClientResourceMapper` → `ProjectResourceMapper`) | REST mapping | – |
| client/employee → project | `ClientDTO`/`EmployeeDTO` embed `ProjectDTO` (converters reuse `ProjectDTOConverter`) | JMS messaging | – |
| reporting → client, user, appinfo | `ReportingServiceImpl` | `snowman-app` | – (uses services only) |

No context reads another context's data through a repository or DAO; the only data access across contexts is through
JPA associations (lazy loading), which go away only when the FKs/associations are replaced by ids.

## Liquibase

`db/liquibase-changelog-schema.xml` includes one changelog per context, in FK order:
`client` → `project` → `employee` → `appinfo` → `user` (`db/changelog/<context>/<context>.changelog.xml`).

- Changesets that already belonged to a single context were moved unchanged and keep their original
  `logicalFilePath` (`/src/main/resources/db/changelog/00X_*.xml`), so their id, author, file path and checksum
  stay the same and existing databases do not re-run them.
- The original `001_Create_Schema.xml` changeset 1 created the tables of three contexts in one SQL block. It was split into
  `client-schema-1`, `project-schema-1` and `employee-schema-1` (identical DDL). Each has a
  `tableExists` precondition with `onFail="CONTINUE"`: databases created by the old changelog skip them without recording a row,
  so a rollback there still runs the original changeset's rollback, not a drop of tables these changesets never created.

## Asynchronous domain events (ActiveMQ)

Changes in the employee, client, project and user contexts are published as events so other contexts (or future
extracted services) can react without a synchronous call.

- Domain (shared kernel): `domain.event.DomainEvent` (`context`, `type` = `CREATED|UPDATED|DELETED`, `aggregateId`, `occurredAt`)
  and the `DomainEventPublisher` port. Each context builds its events with `domain.<context>.event.<Context>Events`.
- `EmployeeServiceImpl`, `ClientServiceImpl`, `ProjectServiceImpl` and `UserServiceImpl` publish after the repository call succeeds;
  nothing is published when the operation throws.
- Infrastructure follows the existing messaging pattern (`PayrollSystemPort`/`PayrollSystemAdapter`, converters, DTOs):
  `DomainEventPort` + `DomainEventAdapter` (also implements `DomainEventPublisher`), `DomainEventDTOConverter`, `DomainEventDTO`.
- Destination: topic `snowman-domain-events-topic` (`messaging.domainEvents.topic`), via `domainEventJmsTemplate` on the shared
  `connectionFactory` (`jms.brokerUrl`). Messages are `ObjectMessage`s carrying a `DomainEventDTO`, with JMS properties
  `context` and `eventType` (usable as selectors, e.g. `context = 'project'`) and correlation id `<context>-<id>`.
- Sending runs on `domainEventTaskExecutor`; broker failures are logged and never fail or slow down the REST call.
  Set `messaging.domainEvents.enabled=false` to switch publishing off.
- The external integrations (`invoice-system-queue`, `payroll-system-queue`, `notification-topic`) are unchanged.

There are no consumers yet: today no context reacts to another context's changes. New consumers should subscribe to the
topic with a `context` selector instead of calling another context's repository.
