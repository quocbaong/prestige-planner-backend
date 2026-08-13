# OpenAPI as-is artifact

- `monolith-as-is.yaml` is the checked-in, manually reviewable route snapshot. It is a route index, not a substitute for the generated schema-rich runtime document.
- `monolith-runtime-as-is.json` is generated from the running monolith by `tools/export-openapi.ps1`. The script validates that the response is OpenAPI and that representative required paths exist before replacing the baseline.
- Runtime Springdoc endpoint is `/api-docs` (configured in `application.yml`), while Swagger UI is `/swagger-ui.html`.
- Runtime JSON is the authoritative request/response/schema baseline for later contract diff. Record its SHA-256 and path count in `docs/phase-0/phase-0-baseline.md` after a successful export.
- Static YAML SHA-256 remains useful for detecting accidental edits to the route index, but it does not prove runtime contract compatibility.
