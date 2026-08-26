# ADR-001: JPA-first persistence standard

- Status: Accepted
- Date: 2026-08-26
- Scope: production microservices in this repository
- Related: `docs/PHASE8_5_JPA_PERSISTENCE_STANDARDIZATION.md`

## Context

The microservices currently contain a mixture of Spring Data JPA, direct
`JdbcTemplate` usage, custom JDBC repository fragments, and JDBC-based
outbox/inbox implementations. This makes transaction boundaries, schema
validation, retry behavior, and database ownership difficult to enforce
consistently during the Phase 8.5 migration.

The Legacy Monolith remains outside this ADR. It is retained for behavior
reference, backfill, comparison, and rollback support.

## Decision

All business persistence in production microservices will be JPA-first:

1. JPA entities represent business persistence and Spring Data `JpaRepository`
   is the default repository boundary.
2. Derived queries, JPQL, projections, and specifications are preferred for
   ordinary queries.
3. PostgreSQL-specific SQL is allowed only in a repository package and must be
   declared with `@Query(nativeQuery = true)`. It must have PostgreSQL
   integration coverage.
4. Atomic updates, upserts, and state transitions use `@Modifying` repository
   methods where appropriate.
5. Controllers, services, consumers, and publishers must not inject or use
   `JdbcTemplate`, `NamedParameterJdbcTemplate`, or `EntityManager` directly.
6. Each persistence-owning service uses only its own database. Cross-service
   foreign keys and JPA relationships are prohibited.
7. Flyway is the sole schema creation/change mechanism. Existing migrations,
   seed data, tables, columns, and data are not rewritten or removed during
   Phase 8.5.
8. Hibernate schema generation is validation-only: persistence-enabled
   production and Docker profiles must set `spring.jpa.hibernate.ddl-auto` to
   `validate`.
9. Outbox/inbox entities and repositories are owned by their service. Domain
   data and outbox records share a transaction; consumers remain idempotent;
   publishers use safe claim/retry semantics and acknowledge Kafka only after
   the database transaction succeeds.

## Transitional exception

The migration uses an explicit live baseline allowlist at
`infrastructure/architecture/jpa-persistence-allowlist.txt`. It contained 17
production files at the start of Step 1 and now records only the remaining
transitional files that still use `JdbcTemplate`. The allowlist is not
permission for new usage: any new production occurrence outside it fails the
architecture check.

After each service migration, its entries must be removed immediately. The
allowlist must be empty before Phase 8.5 is considered complete.

Existing JDBC SQL in an allowlisted legacy implementation is migration debt,
not a supported native-query pattern. New native JPA SQL must satisfy the
repository-package and `@Query(nativeQuery = true)` rules from the moment the
repository is introduced.

## Consequences

- The current migration can proceed service-by-service without hiding new
  persistence violations.
- Payment, outbox/inbox, locking, and idempotency behavior require explicit
  PostgreSQL and concurrency tests during later steps.
- The JDBC starter dependencies remain during Bước 1 and are removed only by
  the corresponding service migration after no code usage remains.

## Guardrails

`infrastructure/scripts/verify-architecture.ps1` is the executable check for
this ADR. Its companion test verifies the current baseline, forbidden API
placement, repository native-query placement, profile configuration, and the
Order/Ticket base-profile exception.
