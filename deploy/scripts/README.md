# Deployment verification

Run these checks from the backend repository root:

```powershell
powershell -ExecutionPolicy Bypass -File deploy/scripts/verify-architecture.ps1
powershell -ExecutionPolicy Bypass -File deploy/scripts/test-verify-architecture.ps1
powershell -ExecutionPolicy Bypass -File deploy/scripts/verify-db-isolation.ps1
```

The architecture checks enforce service dependency and persistence boundaries. The database check verifies that service credentials cannot cross database ownership boundaries.
