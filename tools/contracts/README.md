# Contract checks

From `prestige-planner-backend` run:

```powershell
pwsh ./tools/contracts/contract-check.ps1
```

The check validates every OpenAPI document has the required document sections, validates the AsyncAPI v2.6 sample channel/envelope, checks the JSON envelope/example, and compares required v1 fields against `contracts/compatibility-baseline`. Exit codes are `0` valid, `10` lint/parse/required-field failure, and `11` breaking compatibility change. For authoritative external validation, set `CONTRACT_USE_EXTERNAL_CLI=1`; this runs Redocly and AsyncAPI CLIs via `npx`. It is intentionally manual and is not wired into CI/CD.
