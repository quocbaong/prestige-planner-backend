# AI Service

Independent Python 3.12 and FastAPI service for Prestige Planner AI capabilities.

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python -m pip install -r requirements-dev.txt
.\.venv\Scripts\python -m pytest
.\.venv\Scripts\python -m ruff check app tests
```

The service exposes operational health and metrics endpoints on port `8080` in Docker. Public AI routing remains controlled by the Gateway route configuration.

Run the contract schema suite from `ai-service`:

```powershell
npm install
node --test contracts/contract-schema.test.cjs
```
