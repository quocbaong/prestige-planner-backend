"""Load immutable repository prompts and pin their registered versions."""

import logging
import os
import re
from dataclasses import dataclass, field
from hashlib import sha256
from pathlib import Path
from uuid import UUID, uuid4

from psycopg_pool import ConnectionPool

logger = logging.getLogger(__name__)
PROMPTS_DIR = Path(__file__).resolve().parents[2] / "prompts"
COPILOT_PROMPTS_DIR = Path(__file__).resolve().parent / "copilot"
_IDENTIFIER = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*\Z")


@dataclass(frozen=True)
class Prompt:
    name: str
    version: str
    checksum: str
    text: str = field(repr=False)


def copilot_prompt_name(artifact_type: str) -> str:
    return f"copilot.{artifact_type}"


def load_prompts(directory: Path, *, copilot: bool = False) -> dict[tuple[str, str], Prompt]:
    prompts = {}
    for path in sorted(directory.glob("*/*")):
        if not path.is_file() or path.suffix not in {".md", ".txt"}:
            continue
        name, version = path.parent.name, path.stem
        if not _IDENTIFIER.fullmatch(name) or not _IDENTIFIER.fullmatch(version):
            raise ValueError("Invalid prompt name or version")
        if copilot:
            name = copilot_prompt_name(name)
        key = (name, version)
        if key in prompts:
            raise ValueError(f"Duplicate prompt version {name}:{version}")
        content = path.read_bytes()
        try:
            text = content.decode("utf-8")
        except UnicodeDecodeError:
            raise ValueError(f"Prompt version is not UTF-8: {name}:{version}") from None
        prompts[key] = Prompt(name, version, sha256(content).hexdigest(), text)
    if not prompts:
        raise ValueError("No prompt versions found")
    return prompts


def active_from_environment() -> dict[str, str]:
    raw = os.getenv("AI_PROMPT_ACTIVE", "system:v1")
    active = {}
    for item in raw.split(","):
        parts = item.strip().split(":")
        if len(parts) != 2 or any(not _IDENTIFIER.fullmatch(part) for part in parts):
            raise ValueError("Invalid AI_PROMPT_ACTIVE")
        name, version = parts
        if name in active:
            raise ValueError("Duplicate prompt name in AI_PROMPT_ACTIVE")
        active[name] = version
    return active


class PostgresPromptRepository:
    def __init__(self, pool: ConnectionPool):
        self.pool = pool

    def register(self, prompts: dict[tuple[str, str], Prompt], active: dict[str, str]):
        ids = {}
        changes = []
        with self.pool.connection() as connection, connection.transaction():
            connection.execute("SELECT pg_advisory_xact_lock(721980034186)")
            for key, prompt in prompts.items():
                row = connection.execute(
                    "SELECT id, checksum FROM prompt_versions WHERE name = %s AND version = %s",
                    key,
                ).fetchone()
                if row and row[1] != prompt.checksum:
                    raise ValueError(
                        f"Checksum changed for prompt version {prompt.name}:{prompt.version}"
                    )
                if row:
                    ids[key] = row[0]
                else:
                    ids[key] = uuid4()
                    connection.execute(
                        "INSERT INTO prompt_versions (id, name, version, checksum) "
                        "VALUES (%s, %s, %s, %s)",
                        (ids[key], prompt.name, prompt.version, prompt.checksum),
                    )
            for name, version in active.items():
                old = connection.execute(
                    "SELECT version FROM prompt_versions WHERE name = %s "
                    "AND activated_at IS NOT NULL ORDER BY activated_at DESC, id DESC LIMIT 1",
                    (name,),
                ).fetchone()
                if old is None or old[0] != version:
                    connection.execute(
                        "UPDATE prompt_versions SET activated_at = NULL WHERE name = %s", (name,)
                    )
                    connection.execute(
                        "UPDATE prompt_versions SET activated_at = now() WHERE id = %s",
                        (ids[(name, version)],),
                    )
                    if old:
                        changes.append((name, old[0], version, prompts[(name, version)].checksum))
        for name, old, new, checksum in changes:
            logger.info(
                "prompt activation changed name=%s old_version=%s new_version=%s checksum=%s",
                name, old, new, checksum,
            )
        return ids


class PromptRegistry:
    def __init__(self, repository, directory: Path, active: dict[str, str]):
        prompts = load_prompts(directory)
        if directory == PROMPTS_DIR:
            prompts.update(load_prompts(Path(__file__).parent))
            copilot = load_prompts(COPILOT_PROMPTS_DIR, copilot=True)
            prompts.update(copilot)
            active = {
                "chat": "v1",
                # Each Copilot type runs its newest version unless AI_PROMPT_ACTIVE pins one.
                **{name: max((v for n, v in copilot if n == name), key=lambda v: int(v[1:]))
                   for name, _ in copilot},
                **active,
            }
        for name, version in active.items():
            if (name, version) not in prompts:
                raise ValueError(f"Active prompt version missing: {name}:{version}")
        ids = repository.register(prompts, active)
        self._active = {name: ids[(name, version)] for name, version in active.items()}
        self._by_id = {ids[key]: prompt for key, prompt in prompts.items()}

    def pin_for_run(self, name: str) -> tuple[UUID, str]:
        prompt_id = self._active[name]
        return prompt_id, self.lookup(prompt_id)

    def lookup(self, prompt_version_id: UUID, *, name: str | None = None) -> str:
        prompt = self._by_id[prompt_version_id]
        if name is not None and prompt.name != name:
            raise KeyError(prompt_version_id)
        return prompt.text
