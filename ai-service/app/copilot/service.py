"""Admission and lifecycle for Organizer Copilot. Provider calls belong to the worker."""

from base64 import b64encode
from datetime import UTC, date, datetime
from decimal import Decimal
from pathlib import Path
from uuid import UUID, uuid4

from psycopg.errors import UniqueViolation

from app.copilot.banner_composer import normalize
from app.copilot.quota import DAILY_BILLABLE, charge_text, next_quota_day, quota_day, quota_denial
from app.copilot.repository import GenerationRepository
from app.copilot.settings import get_banner_daily_limit
from app.core.errors import AiError
from app.orchestration.crypto import EncryptionKeyError, ResultCipher
from app.persistence.db import create_pool, serializable, transaction
from app.persistence.repositories.idempotency import lock_and_find, record, request_hash
from app.providers.images import selection
from app.usage.budget import _lock
from app.usage.images import (
    IMAGES_PER_GENERATION,
    NeuronReservation,
    charge_banner,
    refund_banner,
    release_neurons,
    reserve_neurons,
)
from app.usage.pricing import BudgetUnavailable, Pricing

_NEURON_HOLD = "_neuronReservation"
_IDEMPOTENCY_CONSTRAINT = "ai_idempotency_keys_actor_operation_key_key"
_DEFAULT_PRICING = Path(__file__).resolve().parents[2] / "config" / "pricing.example.json"


class QuotaExceeded(AiError):
    def __init__(self, decision, *, system=False):
        detail = {
            "field": "quota",
            "reason": "IMAGE_SYSTEM_QUOTA" if system else decision.reason,
            "resetAt": decision.reset_at.isoformat().replace("+00:00", "Z"),
        }
        if system:
            detail["scope"] = "SYSTEM"
        super().__init__("AI_QUOTA_EXCEEDED", 429, "Generation quota exceeded", [detail])
        self.retry_after = decision.retry_after


def missing():
    raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")


def expired():
    raise AiError("AI_ARTIFACT_EXPIRED", 410, "Generation expired. Submit a new brief.")


def version_conflict(row):
    raise AiError("VERSION_CONFLICT", 409, "Generation version conflict", [
        {"field": "version", "reason": str(row["version"])},
        {"field": "status", "reason": row["status"]},
    ])


def split_job_input(payload: dict) -> tuple[dict, NeuronReservation | None]:
    """Separate the validated request from the worker's durable Cloudflare hold."""
    request = payload.copy()
    hold = request.pop(_NEURON_HOLD, None)
    if hold is None:
        return request, None
    return request, NeuronReservation(
        date.fromisoformat(hold["day"]), Decimal(hold["amount"]), Decimal(hold["cap"]),
    )


class PublicGenerationRepository(GenerationRepository):
    def lock(self, generation_id):
        self.connection.execute(
            "SELECT id FROM generation_artifacts WHERE id = %s FOR UPDATE", (generation_id,),
        )
        return self.get(generation_id)

    def retained_input(self, generation_id):
        # An execution may expire before its input reaches the 24-hour retention limit.
        row = self.connection.execute(
            """
            SELECT encrypted_input FROM generation_artifacts
            WHERE id = %s AND expires_at > now() AND octet_length(encrypted_input) > 0
            """,
            (generation_id,),
        ).fetchone()
        return self.cipher.decrypt(generation_id, row[0]) if row else None

    def mark_banner_charged(self, generation_id):
        self.connection.execute(
            "UPDATE generation_artifacts SET banner_quota_charged = true WHERE id = %s",
            (generation_id,),
        )

    def image(self, generation_id, image_id):
        return self.connection.execute(
            """
            SELECT image.data, image.mime_type
            FROM generation_images AS image
            JOIN generation_artifacts AS generation ON generation.id = image.generation_id
            WHERE generation.id = %s AND image.id = %s
              AND generation.status = 'SUCCEEDED' AND generation.expires_at > now()
            """,
            (generation_id, image_id),
        ).fetchone()


def _banner_used(conn, actor, day) -> int:
    return conn.execute(
        "SELECT count(*) FROM ai_banner_quota "
        "WHERE requester_ref = %s AND day = %s AND state = 'CHARGED'",
        (actor, day),
    ).fetchone()[0]


def _text_used(conn, actor, day) -> int:
    return conn.execute(
        "SELECT count(*) FROM ai_copilot_text_quota WHERE requester_ref = %s AND day = %s "
        f"AND {DAILY_BILLABLE}",
        (actor, day),
    ).fetchone()[0]


class GenerationService:
    def __init__(self, settings):
        self.settings = settings

    def _run(self, work, *, write=False):
        try:
            cipher = ResultCipher.from_secret(self.settings.ai_result_encryption_key.reveal())
        except EncryptionKeyError:
            raise AiError(
                "AI_PROVIDER_UNAVAILABLE", 503, "Generation storage unavailable",
            ) from None

        def run(conn):
            return work(PublicGenerationRepository(conn, cipher))

        with create_pool(self.settings) as pool:
            if write:
                try:
                    return serializable(pool, run)
                except UniqueViolation as exc:
                    # A SERIALIZABLE snapshot can predate an idempotency lock holder's insert.
                    if exc.diag.constraint_name != _IDEMPOTENCY_CONSTRAINT:
                        raise
                    return serializable(pool, run)
            with transaction(pool) as conn:
                return run(conn)

    @staticmethod
    def _owned(row, actor):
        if row is None or row["requester_ref"] != actor:
            missing()
        return row

    @staticmethod
    def _unexpired(row):
        if row["expires_at"] <= datetime.now(UTC):
            expired()

    def quota(self, actor):
        """Today's per-requester Copilot usage, counted exactly as the chargers count it."""
        def read(repo):
            conn = repo.connection
            now = conn.execute("SELECT now()").fetchone()[0].astimezone(UTC)
            day = quota_day(now)
            usage = {}
            for kind, used, limit in (
                ("text", _text_used(conn, actor, day), self.settings.ai_quota_daily),
                ("banner", _banner_used(conn, actor, day), get_banner_daily_limit(conn)),
            ):
                usage[kind] = {"used": used, "limit": limit, "remaining": max(0, limit - used)}
            return {"day": day.isoformat(),
                    "resetAt": next_quota_day(now).isoformat().replace("+00:00", "Z"), **usage}
        return self._run(read)

    def upload_background(self, actor, data):
        from PIL.Image import DecompressionBombError
        try:
            normalized = normalize(data)
        except (OSError, ValueError, SyntaxError, DecompressionBombError):
            raise AiError("AI_INPUT_INVALID", 422, "Invalid banner background") from None
        image_id = uuid4()

        def save(repo):
            conn = repo.connection
            conn.execute("SELECT pg_advisory_xact_lock(hashtext(%s))", ("background:" + actor,))
            count = conn.execute(
                "SELECT count(*) FROM banner_backgrounds "
                "WHERE requester_ref=%s AND expires_at>now()",
                (actor,),
            ).fetchone()[0]
            if count >= 24:
                raise AiError("AI_QUOTA_EXCEEDED", 429, "Background upload limit reached")
            encrypted = repo.cipher.encrypt(image_id, {"image": b64encode(normalized).decode()})
            expiry = conn.execute(
                "INSERT INTO banner_backgrounds(id,requester_ref,encrypted_content) "
                "VALUES (%s,%s,%s) RETURNING expires_at", (image_id, actor, encrypted),
            ).fetchone()[0]
            return {"id": str(image_id), "expiresAt": expiry.isoformat()}

        return self._run(save, write=True)

    def background(self, actor, image_id):
        image = self._run(lambda repo: repo.background(actor, image_id))
        if image is None:
            missing()
        return image

    def metadata(self, actor, generation_id):
        return self._run(lambda repo: self._owned(repo.get(generation_id), actor))

    def detail(self, actor, generation_id):
        def read(repo):
            row = self._owned(repo.get(generation_id), actor)
            self._unexpired(row)
            result = None
            if row["status"] == "SUCCEEDED":
                result = repo.read_result(generation_id)
                if result is None:
                    expired()
            return row, result

        return self._run(read)

    def image(self, actor, generation_id, image_id):
        def read(repo):
            row = self._owned(repo.get(generation_id), actor)
            self._unexpired(row)
            image = repo.image(generation_id, image_id)
            if image is None:
                self._unexpired(row)
                missing()
            return image

        return self._run(read)

    def _command(self, actor, command, key, body, apply):
        operation = f"copilot.generation.{command}"
        digest = request_hash(body)

        def execute(repo):
            conn = repo.connection
            replay = lock_and_find(conn, actor, operation, key, digest)
            if replay is not None:
                return UUID(replay[1]), True
            _lock(conn)
            row = apply(repo)
            record(conn, actor, operation, key, digest, str(row["id"]))
            return row, False

        return self._run(execute, write=True)

    def _create(self, repo, actor, payload, *, retry_of=None):
        conn = repo.connection
        generation_id = uuid4()
        now = conn.execute("SELECT now()").fetchone()[0].astimezone(UTC)
        banner = payload["type"] == "BANNER"
        if banner:
            if payload.get("improveFrom"):
                parent_id = UUID(payload["improveFrom"])
                parent = self._owned(repo.lock(parent_id), actor)
                self._unexpired(parent)
                if (parent["type"] != "BANNER" or parent["status"] != "SUCCEEDED"
                        or str(parent["event_id"] or "") != (payload.get("eventId") or "")):
                    missing()
                previous = repo.read_result(parent_id)
                if not previous or not previous.get("suggestions"):
                    raise AiError("AI_INPUT_INVALID", 422, "No banner suggestions available")
                original = repo.read_input(parent_id)
                if not original:
                    expired()
                if original.get("improveFrom"):
                    raise AiError("AI_INPUT_INVALID", 422, "Already improved")
                pending = original.pop("_improvement", None)
                if pending:
                    child = repo.get(UUID(pending))
                    if child and child["status"] in {"QUEUED", "RUNNING", "SUCCEEDED"}:
                        version_conflict(parent)
                # Serialize competing requests before charging. Failed jobs can be retried.
                conn.execute(
                    "UPDATE generation_artifacts SET encrypted_input=%s WHERE id=%s",
                    (repo.cipher.encrypt(parent_id, {**original,
                                                     "_improvement": str(generation_id)}),
                     parent_id),
                )
                items = previous["artifact"]["images"]
                if any(item.get("suggestion") for item in items):
                    # Restore the selected version, even if another photo is now in the editor.
                    original, _ = split_job_input(original)
                    payload = {**original, "improveFrom": str(parent_id),
                               "_edit": {"images": items,
                                         "photoPlan": previous.get("_photoPlan"),
                                         "adjustments": previous.get("_adjustments", {}),
                                         "provider": previous["artifact"]["provider"]}}
                else:
                    # Previously saved whole-set reviews have no per-image mapping.
                    payload = {**payload, "_feedback": previous["suggestions"]}
            if payload.get("backgroundId"):
                found = conn.execute(
                    "SELECT 1 FROM banner_backgrounds WHERE id=%s AND requester_ref=%s "
                    "AND expires_at > now() + (%s * interval '1 second')",
                    (payload["backgroundId"], actor, self.settings.ai_banner_run_deadline_seconds),
                ).fetchone()
                if not found:
                    expired()
            limit = get_banner_daily_limit(conn)
            used = _banner_used(conn, actor, quota_day(now))
            if used >= limit:
                raise QuotaExceeded(quota_denial("BANNER_DAILY_LIMIT", next_quota_day(now), now))
            if (not payload.get("backgroundId")
                    and selection.choose(self.settings)[0] == "cloudflare"):
                payload = self._hold_neurons(conn, payload, now)
        else:
            decision = charge_text(conn, generation_id, actor, self.settings, now=now)
            if not decision.allowed:
                raise QuotaExceeded(decision)

        row = repo.create(
            generation_id, requester_ref=actor, generation_type=payload["type"],
            event_id=UUID(payload["eventId"]) if "eventId" in payload else None,
            input_payload=payload, form_revision=payload.get("formRevision"), retry_of=retry_of,
        )
        if banner:
            decision = charge_banner(conn, generation_id, actor, limit, now=now)
            if not decision.allowed:
                raise QuotaExceeded(decision)
            repo.mark_banner_charged(generation_id)
        return row

    def _hold_neurons(self, conn, payload, now):
        count = IMAGES_PER_GENERATION
        if payload.get("_edit"):
            count = sum(bool(i.get("suggestion")) for i in payload["_edit"]["images"]
                        if i.get("source") != "USER_BACKGROUND")
            if not count:
                return payload
        try:
            pricing = Pricing.load(self.settings.ai_pricing_config or _DEFAULT_PRICING)
            price = pricing.resolve("cloudflare", self.settings.ai_image_cf_model, now)
            if price.neurons_per_image is None or price.neurons_per_image <= 0:
                raise BudgetUnavailable("Cloudflare neuron rate unavailable")
        except BudgetUnavailable:
            raise AiError("AI_PROVIDER_UNAVAILABLE", 503, "Image admission unavailable") from None
        decision = reserve_neurons(
            conn, day=now.date(),
            amount=price.neurons_per_image * count,
            cap=self.settings.ai_image_neuron_daily_cap,
        )
        if not decision.allowed:
            raise QuotaExceeded(decision, system=True)
        hold = decision.reservation
        return {**payload, _NEURON_HOLD: {
            "day": hold.day.isoformat(), "amount": str(hold.amount), "cap": str(hold.cap),
        }}

    def create(self, actor, key, payload):
        return self._command(
            actor, "create", key, payload, lambda repo: self._create(repo, actor, payload),
        )

    def cancel(self, actor, key, generation_id, version):
        def apply(repo):
            row = self._owned(repo.lock(generation_id), actor)
            self._unexpired(row)
            if row["version"] != version or row["status"] not in {"QUEUED", "RUNNING"}:
                version_conflict(row)
            hold = None
            if row["type"] == "BANNER" and row["provider_call_started_at"] is None:
                payload = repo.retained_input(generation_id)
                if payload is not None:
                    _, hold = split_job_input(payload)
            cancelled = repo.cas_update(
                generation_id, version, status="CANCELLED",
                error_code="AI_CANCELLED", retryable=False,
            )
            if row["type"] == "BANNER" and cancelled["purged_image_count"] == 0:
                refund_banner(repo.connection, generation_id)
            if hold is not None:
                release_neurons(repo.connection, hold)
            return cancelled

        return self._command(actor, "cancel", key, {
            "id": str(generation_id), "expectedVersion": version,
        }, apply)

    def retry(self, actor, key, generation_id, version):
        def apply(repo):
            row = self._owned(repo.lock(generation_id), actor)
            self._unexpired(row)
            if row["version"] != version or row["status"] not in {"FAILED", "EXPIRED"}:
                version_conflict(row)
            payload = repo.retained_input(generation_id)
            if payload is None:
                expired()
            if not row["retryable"]:
                version_conflict(row)
            request, _ = split_job_input(payload)
            return self._create(repo, actor, request, retry_of=generation_id)

        return self._command(actor, "retry", key, {
            "id": str(generation_id), "expectedVersion": version,
        }, apply)
