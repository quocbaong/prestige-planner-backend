"""Render production Compose and exercise deploy.sh without a daemon or a VPS."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

from smoke_deploy import wait_ready

ROOT = Path(__file__).resolve().parents[1]
FILES = ["docker-compose.yml", "docker-compose.observability.yml", "docker-compose.prod.yml"]

# Use a deterministic clock and a fake Docker CLI in a disposable project.
DOCKER = r"""#!/bin/sh
set -eu
case "$1" in
  inspect) echo "probe history $4"; exit 0 ;;
  tag|image) echo "$*" >> actions; exit 0 ;;
  compose) shift 9 ;;
  *) exit 99 ;;
esac
if [ "$1" = ps ] && [ "$#" = 1 ]; then exit 0; fi
case "$1 $2" in
  "config --services") cat services ;;
  "config --images") echo "example/user:$IMAGE_TAG" ;;
  "config --quiet"|"pull --quiet"|"ps -q"|"ps -a"|"logs --no-color") ;;
  "up -d")
    shift 3
    echo "$IMAGE_TAG up $*" >> actions
    if [ "$IMAGE_TAG" = bbb ] && [ "$SCENARIO" = rollback ] && [ "$1" = ticket-service ]; then
      touch outage
      exit 1
    fi ;;
  *) exit 98 ;;
esac
if [ "$1" = ps ] && [ "$2" = -a ]; then
  [ "$#" -gt 2 ] || exit 0
  if [ "$3" = -q ]; then echo "$4"; exit 0; fi
  shift 4
  for service do
    case "$service" in
      kafka)
        if [ -f outage ] || [ "$SCENARIO" = stuck ]; then
          echo 'kafka|running|unhealthy|0'
          if [ "$IMAGE_TAG" = aaa ]; then echo 'waiting for kafka' >> actions; rm -f outage; fi
          continue
        fi ;;
      user-service)
        if [ ! -f warmed ]; then
          touch warmed
          echo 'user-service|running|starting|0'
          continue
        fi ;;
      ai-worker) echo 'ai-worker|running||0'; continue ;;
      ai-migrate) echo 'ai-migrate|exited||0'; continue ;;
      gateway-service) if [ "$SCENARIO" = missing ]; then continue; fi ;;
    esac
    echo "$service|running|healthy|0"
  done
fi
"""


class SmokeReadiness(unittest.TestCase):
    @patch("smoke_deploy.time.sleep")
    def test_last_batch_recovers(self, sleep):
        rows = "ai-migrate|exited||0\nai-worker|running||0\nai-service|running|healthy|0\n"
        compose = Mock(side_effect=[rows + "chat-service|running|starting|0",
                                    rows + "chat-service|running|healthy|0"])
        wait_ready(compose, ["ai-migrate", "ai-worker", "ai-service", "chat-service"])
        sleep.assert_called_once_with(5)

    def test_only_successful_migration_may_exit(self):
        for name, code in [("ai-migrate", 1), ("ai-worker", 0), ("chat-service", 0)]:
            with self.subTest(name=name), self.assertRaisesRegex(SystemExit, f"{name} exited with code {code}"):
                wait_ready(Mock(return_value=f"{name}|exited||{code}"), [name])

    def test_missing_or_unhealthy_service_blocks_success(self):
        for row in ["", "chat-service|running|unhealthy|0", "chat-service|running||0"]:
            with self.subTest(row=row), self.assertRaisesRegex(SystemExit, "chat-service"):
                wait_ready(Mock(return_value=row), ["chat-service"], timeout=0)


class Deployment(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        compose = ["docker-compose"] if shutil.which("docker-compose") else ["docker", "compose"]
        with tempfile.TemporaryDirectory() as directory:
            env = Path(directory) / "test.env"
            keys = set(re.findall(r"\$\{(\w+):\?", "".join((ROOT / f).read_text("utf8") for f in FILES)))
            env.write_text("".join(f"{key}=dummy\n" for key in keys))
            args = [*compose, "--env-file", str(env), "--profile", "all"]
            for file in FILES:
                args.extend(["-f", file])
            config = subprocess.check_output([*args, "config", "--format", "json"], cwd=ROOT)
            cls.services = json.loads(config)["services"]

    def test_spring_probes(self):
        spring = {name: service["healthcheck"] for name, service in self.services.items()
                  if "JAVA_TOOL_OPTIONS" in service.get("environment", {})}
        self.assertEqual(len(spring), 9)
        for name, probe in spring.items():
            port = {"auth-service": 8081, "user-service": 8082}.get(name, 8080)
            self.assertIn(f":{port}/actuator/health/readiness", " ".join(probe["test"]), name)
            self.assertIn(probe["start_period"], ["480s", "8m0s", "8m"], name)
            self.assertEqual((probe["interval"], probe["timeout"], probe["retries"]), ("10s", "5s", 15), name)

    def deploy(self, scenario, expected_exit):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            for file in ["scripts/deploy.sh", "scripts/health-check.sh", FILES[1]]:
                (root / file).write_text((ROOT / file).read_text("utf8"), encoding="utf8", newline="\n")
            (root / ".env").touch()
            (root / ".deployed-tag").write_text("aaa")
            (root / "services").write_text("\n".join(self.services) + "\n", newline="\n")
            (root / "bin").mkdir()
            for name, script in {
                "docker": DOCKER,
                "sleep": '#!/bin/sh\necho sleep >> actions\necho $(( $(cat now) + 10 )) > now\n',
                "date": '#!/bin/sh\ncat now\n',
                "curl": '#!/bin/sh\necho gateway >> actions\n',
            }.items():
                path = root / "bin" / name
                path.write_text(script, newline="\n")
                path.chmod(0o755)
            (root / "now").write_text("0")
            shell = "sh" if os.name != "nt" else Path(shutil.which("git")).parents[1] / "bin/sh.exe"
            result = subprocess.run(
                [shell, "-c", 'export PATH="$PWD/bin:$PATH"; exec sh scripts/deploy.sh'],
                cwd=root, capture_output=True, text=True, timeout=60,
                env=dict(os.environ, IMAGE_TAG="bbb", SCENARIO=scenario, READY_TIMEOUT_SECONDS="20",
                         DEPLOY_DETACH="0", BUILD_LOCAL="0", AUTO_ROLLBACK="1"),
            )
            self.assertEqual(result.returncode, expected_exit, result.stdout + result.stderr)
            self.assertEqual((root / ".deployed-tag").read_text().strip(), "aaa" if expected_exit else "bbb")
            actions = (root / "actions").read_text()
            self.assertNotIn("grafana", actions)
            if expected_exit:
                self.assertNotIn("tag ", actions)
            return actions, result.stderr

    def test_slow_start(self):
        actions, _ = self.deploy("slow", 0)
        self.assertIn("auth-service user-service\nsleep\nbbb up ticket-service marketplace-service", actions)
        self.assertIn("event-service notification-service\nbbb up gateway-service payment-service", actions)
        self.assertIn("gateway\ntag example/user:bbb example/user:deployed", actions)

    def test_rollback_waits_for_kafka(self):
        actions, errors = self.deploy("rollback", 1)
        self.assertIn("probe history kafka", errors)
        self.assertIn("waiting for kafka\nsleep\naaa up auth-service user-service", actions)
        self.assertIn("aaa up gateway-service payment-service", actions)
        self.assertIn("Rolled back to aaa", errors)

    def test_persistent_kafka_failure(self):
        actions, errors = self.deploy("stuck", 3)
        self.assertNotIn("auth-service", actions)
        self.assertIn("Timed out", errors)

    def test_missing_gateway(self):
        actions, errors = self.deploy("missing", 3)
        self.assertNotIn("\ngateway\n", actions)
        self.assertIn("Not ready: gateway-service", errors)


if __name__ == "__main__":
    unittest.main()
