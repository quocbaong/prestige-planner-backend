# Phase 0 baseline and runbook

Date: 2026-08-12 (Asia/Bangkok). Scope is safety net only; no Maven module reorganization or service extraction.

## Commands

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'
$env:MAVEN_OPTS='-Dmaven.repo.local=D:\prestige-planner\.m2\repository'
mvn -DskipTests compile
mvn test
.
tools\export-openapi.ps1 -BaseUrl http://localhost:8080 -Output docs/openapi/monolith-runtime-as-is.json
.
docs\phase-0-smoke-test.ps1
```

Frontend:

```powershell
cd ..\prestige-planner-frontend
npm run build
npm run lint
```

## Recorded baseline

- Backend compile: PASS with JDK 21.
- Minimal Phase 0 tests: PASS (10 tests: 7 contract/characterization/inventory, 3 authorization).
- Runtime smoke: PENDING. The runtime is now reachable, but the complete API/UI flow checklist in `phase-0-runtime-smoke-test-cases.md` has not yet been executed and recorded.
- Frontend consumer inventory: `src/services/*`, `src/lib/axios.js`, `src/stores/AuthContext.jsx`, router and pages are recorded in `phase-0-inventory.md`.
- Mobile: empty/no implementation; unchanged.
- OpenAPI route snapshot: `docs/openapi/monolith-as-is.yaml`. Runtime export is reproducible with `tools/export-openapi.ps1`.
- OpenAPI route snapshot SHA-256: `51E1B8394D8B45A2AE4B3482D1CAB73F1CFB965267AA7B1E6A768180C148AB8E`.
- Runtime OpenAPI export: PASS on 2026-08-13. `docs/openapi/monolith-runtime-as-is.json` was exported from `http://localhost:8080/api-docs`; OpenAPI `3.0.1`, 65 paths, 81 schemas, one security scheme, 56,980 bytes; SHA-256 `e23e8f4eca3d3775e2a4e00bf85f7876f677d20e293b4f602fcbe38189e72249`.
- Database snapshot: `phase-0-schema-snapshot.md`; Flyway V1–V20 unchanged.
- Seed: `phase-0-seed-version.md`.
- Backend full test suite: PASS (10 tests, 0 failures, 0 errors), rerun on 2026-08-12 after inventory/OpenAPI corrections.
- Frontend production build: PASS. Frontend lint: existing baseline failure (84 errors, 11 warnings); no broad lint cleanup included in Phase 0.

## Sensitive configuration review

The source history/config exposed credential material in the backend `.env`/previous example values and compose defaults. Values are intentionally omitted from this report. Rotate: SMTP username/password, Cloudinary API key/secret, ngrok auth token, and any JWT/QR signing secrets that were ever shared. `.env.example` now contains placeholders; application mail credentials no longer have source-embedded defaults. Local database/pgAdmin defaults remain development-only and must not be promoted.

## Acceptance checks

- Organizer routes require `ROLE_ORGANIZER`; 401/403/200 are covered.
- No `organizer@test.com` or `attendee@test.com` fallback remains in production controllers.
- Existing successful response DTOs were not redesigned.
- Error responses now expose `code`, `message`, `correlationId`, `details`; success contracts remain as-is.
