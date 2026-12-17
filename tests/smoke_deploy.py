"""Run a disposable local Compose smoke test. Use --config-only without a daemon."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
FILES = ["docker-compose.yml", "docker-compose.prod.yml"]


def wait_ready(compose, expected, timeout=720):
    """Match deploy.sh, including the one-shot migration and probe-less worker."""
    deadline = time.monotonic() + timeout
    last = None
    while True:
        rows = compose("ps", "-a", "--format", "{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}",
                       *expected, capture=True)
        pending = dict.fromkeys(expected, "missing")
        for row in rows.splitlines():
            name, state, health, code = row.split("|")
            if name == "ai-migrate" and state == "exited" and code == "0":
                pending.pop(name, None)
            elif state in ("exited", "dead"):
                raise SystemExit(f"{name} {state} with code {code}")
            elif name != "ai-migrate" and state == "running" and (
                health == "healthy" or (name == "ai-worker" and not health)
            ):
                pending.pop(name, None)
            else:
                pending[name] = health or state
        if not pending:
            return
        if pending != last:
            print("Waiting for", pending, flush=True)
            last = pending
        if time.monotonic() >= deadline:
            raise SystemExit(f"Readiness timed out after {timeout}s: {pending}")
        time.sleep(5)


def smoke(tmp, config_only):
    project = "pp-smoke-" + secrets.token_hex(6)
    source = "\n".join((ROOT / f).read_text("utf8") for f in FILES)
    # Shell exports override --env-file. Exclude application settings from both sources.
    keys = set(re.findall(r"\$\{(\w+)", source))
    env = {k: v for k, v in os.environ.items() if k not in keys and not k.startswith("COMPOSE_")}
    values = {k: secrets.token_hex(32) for k in re.findall(r"\$\{(\w+):\?", source)}
    for key in values:
        if key.endswith("_ENCRYPTION_KEY"):
            values[key] = base64.b64encode(secrets.token_bytes(32)).decode()
        elif key.endswith("_URL"):
            values[key] = "https://smoke.invalid/" + key.lower()
    # Production requires a nonempty value during interpolation. The test override
    # clears it before startup so the registrar never contacts the real PayOS API.
    values.update(IMAGE_REGISTRY="localhost/" + project, IMAGE_TAG="smoke",
                  STORAGE_S3_ACCESS_KEY=secrets.token_hex(10), STORAGE_S3_PUBLIC_ENDPOINT="https://files.invalid",
                  PAYOS_WEBHOOK_URL="disabled-for-smoke", MANAGEMENT_TRACING_SAMPLING_PROBABILITY="0",
                  SMTP_HOST="smtp.invalid", SMTP_PORT="587", SMTP_USER="smoke@example.invalid",
                  EMAIL_FROM="smoke@example.invalid", GOOGLE_CLIENT_ID="smoke.apps.googleusercontent.com")
    env_file = tmp / "smoke.env"
    env_file.write_text("".join(f"{k}={v}\n" for k, v in values.items()))
    override = tmp / "smoke.yml"
    override.write_text("""services:
  payment-service:
    environment:
      PAYOS_WEBHOOK_URL: ""
  minio:
    ports: !reset []
  gateway-service:
    ports: !override ["127.0.0.1::8080"]
""")
    cli = ["docker-compose"] if shutil.which("docker-compose") else ["docker", "compose"]
    cli += ["--env-file", str(env_file), "--profile", "all", "-p", project, "--parallel", "2"]
    for file in [*FILES, override]:
        cli += ["-f", str(file)]

    def compose(*args, capture=False, check=True):
        return subprocess.run([*cli, *args], cwd=ROOT, env=env, check=check, text=True,
                              encoding="utf-8", errors="replace",
                              stderr=subprocess.PIPE if args[0] == "up" else None,
                              stdout=subprocess.PIPE if capture else None).stdout

    cfg = json.loads(compose("config", "--format", "json", capture=True))
    services = cfg["services"]
    if services["payment-service"]["environment"].get("PAYOS_WEBHOOK_URL") != "":
        raise SystemExit("Refusing to register a PayOS webhook in a local smoke test")
    if cfg["name"] != project or any(not v["name"].startswith(project + "_")
                                     for k in ["networks", "volumes"] for v in cfg[k].values()):
        raise SystemExit("Refusing to use shared networks or volumes")
    images = {}
    for name, service in services.items():
        settings = service.get("environment", {})
        if "JAVA_TOOL_OPTIONS" in settings and settings.get("MANAGEMENT_TRACING_SAMPLING_PROBABILITY") != "0":
            raise SystemExit(f"Unexpected tracing configuration for {name}")
        for port in service.get("ports", []):
            if name != "gateway-service" or port.get("host_ip") != "127.0.0.1" or port.get("published"):
                raise SystemExit(f"Unexpected published port for {name}")
        if "build" in service:
            image = service["image"]
            if not image.startswith(values["IMAGE_REGISTRY"] + "/"):
                raise SystemExit(f"Unexpected build tag for {name}")
            images[image] = name

    script = (ROOT / "scripts/deploy.sh").read_text("utf8")
    batches = [s.split() for s in re.findall(r"^  start_batch (.*?) \|\| return 1", script, re.M)]
    if len(batches) != 5:
        raise SystemExit("Review the batch order in scripts/deploy.sh")
    batches.append(sorted(set(services).difference(*batches)))
    seen = set()
    for i, batch in enumerate(batches, 1):
        seen.update(batch)
        for name in batch:
            if set(services[name].get("depends_on", {})) - seen:
                raise SystemExit(f"Dependency scheduled too late for {name}")
        print(f"Batch {i}: {' '.join(batch)}", flush=True)
    if config_only:
        return

    endpoint = subprocess.check_output(
        ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"], env=env, text=True
    ).strip()
    if not all(host.startswith(("npipe://", "unix://")) for host in (endpoint, env.get("DOCKER_HOST", endpoint))):
        raise SystemExit("Select a local Docker Desktop context before testing")
    if subprocess.run(["docker", "version", "--format", "{{.Server.Version}}"], env=env).returncode:
        raise SystemExit("Cannot access Docker Engine. No test containers were started.")
    print("Local test project:", project, flush=True)
    batch = []
    try:
        compose("build", *images.values())
        for i, batch in enumerate(batches, 1):
            print(f"Starting batch {i}: {' '.join(batch)}", flush=True)
            compose("up", "-d", "--no-build", *batch)
            wait_ready(compose, services if i == len(batches) else batch)
        compose("ps", "-a")
        address = compose("port", "gateway-service", "8080", capture=True).strip()
        with urllib.request.urlopen(f"http://{address}/actuator/health/readiness", timeout=10) as response:
            if json.load(response)["status"] != "UP":
                raise SystemExit("Gateway readiness failed")
        print("PASS: gateway is UP and all startup batches completed")
    except (Exception, SystemExit) as error:
        compose("ps", "-a", check=False)
        if batch:
            compose("logs", "--tail", "20", "--no-color", *batch, check=False)
        detail = error.stderr.strip() if isinstance(error, subprocess.CalledProcessError) and error.stderr else str(error)
        raise SystemExit(f"Smoke test failed: {detail}") from None
    finally:
        compose("down", "--volumes", "--timeout", "15")
        subprocess.run(["docker", "image", "rm", *images], env=env, check=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config-only", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        smoke(Path(directory), args.config_only)
