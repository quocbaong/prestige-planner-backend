"""Copilot storage. Callers own the transaction for each database operation.

Commit claims and provider start markers before making provider calls.
"""

import logging
from base64 import b64decode
from typing import Any
from uuid import UUID

from psycopg import Connection
from psycopg.rows import dict_row

from app.core.errors import AiError
from app.orchestration.crypto import ResultCipher

logger = logging.getLogger(__name__)

_METADATA = """
    id, requester_ref, event_id, type, status, version, form_revision, source_revision,
    retry_of, provider, error_code, retryable, lease_owner, lease_until, fencing_token,
    provider_call_started_at, next_attempt_at, banner_quota_charged, expires_at,
    created_at, updated_at
"""
_ACTIVE_LEASE = """
    status = 'RUNNING' AND fencing_token = %s AND lease_until > now() AND expires_at > now()
"""


class GenerationRepository:
    def __init__(self, connection: Connection, cipher: ResultCipher):
        self.connection = connection
        self.cipher = cipher

    def create(
        self,
        generation_id: UUID,
        *,
        requester_ref: str,
        generation_type: str,
        input_payload: dict,
        event_id: UUID | None = None,
        form_revision: int | None = None,
        source_revision: str | None = None,
        retry_of: UUID | None = None,
    ) -> dict[str, Any]:
        encrypted_input = self.cipher.encrypt(generation_id, input_payload)
        with self.connection.cursor(row_factory=dict_row) as cursor:
            cursor.execute(
                f"""
                INSERT INTO generation_artifacts (
                    id, requester_ref, event_id, type, encrypted_input, form_revision,
                    source_revision, retry_of, expires_at
                )
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s, now() + interval '24 hours')
                RETURNING {_METADATA}
                """,
                (generation_id, requester_ref, event_id, generation_type, encrypted_input,
                 form_revision, source_revision, retry_of),
            )
            return cursor.fetchone()

    def get(self, generation_id: UUID) -> dict[str, Any] | None:
        """Read metadata for the caller's access and expiry checks."""
        with self.connection.cursor(row_factory=dict_row) as cursor:
            cursor.execute(
                f"SELECT {_METADATA} FROM generation_artifacts WHERE id = %s", (generation_id,)
            )
            return cursor.fetchone()

    def read_input(self, generation_id: UUID) -> dict | None:
        row = self.connection.execute(
            """
            SELECT encrypted_input FROM generation_artifacts
            WHERE id = %s AND expires_at > now() AND status NOT IN ('CANCELLED', 'EXPIRED')
            """,
            (generation_id,),
        ).fetchone()
        return self.cipher.decrypt(generation_id, row[0]) if row else None

    def read_result(self, generation_id: UUID) -> dict | None:
        row = self.connection.execute(
            """
            SELECT encrypted_result FROM generation_artifacts
            WHERE id = %s AND expires_at > now() AND status = 'SUCCEEDED'
            """,
            (generation_id,),
        ).fetchone()
        return self.cipher.decrypt(generation_id, row[0]) if row and row[0] is not None else None

    def cas_update(
        self,
        generation_id: UUID,
        expected_version: int,
        *,
        status: str,
        fencing_token: int | None = None,
        result: dict | None = None,
        provider: str | None = None,
        error_code: str | None = None,
        retryable: bool | None = None,
    ) -> dict[str, Any]:
        """Cancel an active generation or finish an owned lease with a validated result."""
        if status not in {"CANCELLED", "SUCCEEDED", "FAILED"}:
            raise ValueError("Invalid generation transition")
        if (status == "SUCCEEDED") != (result is not None):
            raise ValueError("A result is required exactly when the generation succeeds")
        if status != "CANCELLED" and fencing_token is None:
            raise ValueError("Finishing a generation requires a fencing token")

        encrypted_result = (
            self.cipher.encrypt(generation_id, result) if result is not None else None
        )
        if status == "CANCELLED" and fencing_token is None:
            condition = "status IN ('QUEUED', 'RUNNING') AND expires_at > now()"
            lease_params = ()
        else:
            condition = _ACTIVE_LEASE
            lease_params = (fencing_token,)
        with self.connection.transaction(), self.connection.cursor(row_factory=dict_row) as cursor:
            cursor.execute(
                f"""
                UPDATE generation_artifacts
                SET status = %s, version = version + 1, updated_at = now(),
                    lease_owner = NULL, lease_until = NULL, encrypted_result = %s,
                    encrypted_input = CASE WHEN %s THEN ''::bytea ELSE encrypted_input END,
                    provider = COALESCE(%s, provider), error_code = %s, retryable = %s
                WHERE id = %s AND version = %s AND {condition}
                RETURNING {_METADATA}
                """,
                (status, encrypted_result, status == "CANCELLED", provider, error_code, retryable,
                 generation_id, expected_version, *lease_params),
            )
            row = cursor.fetchone()
            if row is None:
                raise AiError("VERSION_CONFLICT", 409, "Generation version conflict")
            if status == "CANCELLED":
                # The quota refund decision needs to know if any draft image had been saved.
                row["purged_image_count"] = self._delete_images([generation_id])
            return row

    def claim(self, owner: str, *, lease_seconds: int = 30) -> dict[str, Any] | None:
        """Claim one runnable row. Reclaim preserves any existing provider start marker."""
        if lease_seconds <= 0:
            raise ValueError("Lease duration must be positive")
        with self.connection.cursor(row_factory=dict_row) as cursor:
            cursor.execute(
                f"""
                WITH candidate AS (
                    SELECT id FROM generation_artifacts
                    WHERE status IN ('QUEUED', 'RUNNING')
                      AND (status = 'QUEUED' OR lease_until <= now())
                      AND next_attempt_at <= now() AND expires_at > now()
                    ORDER BY next_attempt_at, created_at, id
                    FOR UPDATE SKIP LOCKED LIMIT 1
                )
                UPDATE generation_artifacts
                SET status = 'RUNNING', lease_owner = %s,
                    lease_until = now() + (%s * interval '1 second'),
                    fencing_token = fencing_token + 1, updated_at = now(),
                    version = version + CASE WHEN status = 'QUEUED' THEN 1 ELSE 0 END
                WHERE id = (SELECT id FROM candidate)
                RETURNING {_METADATA}
                """,
                (owner, lease_seconds),
            )
            return cursor.fetchone()

    def mark_provider_call_started(self, generation_id: UUID, fencing_token: int) -> bool:
        """Authorize the first call only once, even across lease reclamation."""
        result = self.connection.execute(
            f"""
            UPDATE generation_artifacts SET provider_call_started_at = now(), updated_at = now()
            WHERE id = %s AND {_ACTIVE_LEASE} AND provider_call_started_at IS NULL
            """,
            (generation_id, fencing_token),
        )
        return result.rowcount == 1

    def store_image(
        self,
        generation_id: UUID,
        fencing_token: int,
        *,
        image_id: UUID,
        mime_type: str,
        width: int,
        height: int,
        data: bytes,
    ) -> bool:
        # Update the parent to serialize image writes with cancellation and expiry.
        result = self.connection.execute(
            f"""
            WITH owned AS (
                UPDATE generation_artifacts SET updated_at = now()
                WHERE id = %s AND {_ACTIVE_LEASE} AND type = 'BANNER'
                RETURNING id
            )
            INSERT INTO generation_images (id, generation_id, mime_type, width, height, data)
            SELECT %s, id, %s, %s, %s, %s FROM owned
            """,
            (generation_id, fencing_token, image_id, mime_type, width, height, data),
        )
        return result.rowcount == 1

    def background(self, actor, background_id):
        row = self.connection.execute(
            "SELECT encrypted_content FROM banner_backgrounds "
            "WHERE id=%s AND requester_ref=%s AND expires_at>now()",
            (background_id, actor),
        ).fetchone()
        if not row:
            return None
        return b64decode(self.cipher.decrypt(background_id, row[0])["image"])

    def purge_expired(self, *, limit: int = 100) -> int:
        """Purge payloads and release unused admissions under the serializable budget lock."""
        if limit <= 0:
            raise ValueError("Purge limit must be positive")
        with self.connection.transaction():
            rows = self.connection.execute(
                """
                WITH candidates AS (
                    SELECT generation.id, generation.type, generation.status,
                           generation.provider_call_started_at, generation.encrypted_input
                    FROM generation_artifacts AS generation
                    WHERE generation.expires_at <= now()
                      AND (
                          octet_length(generation.encrypted_input) > 0
                          OR generation.encrypted_result IS NOT NULL
                          OR EXISTS (
                              SELECT 1 FROM generation_images
                              WHERE generation_id = generation.id
                          )
                      )
                    ORDER BY expires_at, id
                    FOR UPDATE SKIP LOCKED LIMIT %s
                )
                UPDATE generation_artifacts
                SET status = CASE WHEN generation_artifacts.status IN ('QUEUED', 'RUNNING')
                                  THEN 'EXPIRED'
                                  ELSE generation_artifacts.status END,
                    version = version + CASE
                        WHEN generation_artifacts.status IN ('QUEUED', 'RUNNING') THEN 1
                        ELSE 0 END,
                    updated_at = now(),
                    encrypted_input = ''::bytea, encrypted_result = NULL,
                    lease_owner = NULL, lease_until = NULL
                FROM candidates
                WHERE generation_artifacts.id = candidates.id
                RETURNING candidates.id, candidates.type, candidates.status,
                          candidates.provider_call_started_at, candidates.encrypted_input
                """,
                (limit,),
            ).fetchall()
            # Keep the old encrypted admission hold until its release commits with the purge.
            # Started calls remain conservatively counted: expiry is not proof of zero spend.
            from app.copilot.service import split_job_input
            from app.usage.images import release_neurons

            for generation_id, kind, status, started, encrypted_input in rows:
                if (kind == "BANNER" and status in {"QUEUED", "RUNNING"}
                        and started is None and encrypted_input):
                    try:
                        payload = self.cipher.decrypt(generation_id, encrypted_input)
                    except ValueError:
                        # A rotated key or a damaged row must never block every later purge.
                        # The hold then stays counted as spent, the conservative side.
                        logger.warning("Expired generation %s: admission hold did not decrypt; "
                                       "purging without releasing it", generation_id)
                        continue
                    _, hold = split_job_input(payload)
                    if hold is not None:
                        release_neurons(self.connection, hold)
            if rows:
                self._delete_images([row[0] for row in rows])
            return len(rows)

    def _delete_images(self, generation_ids: list[UUID]) -> int:
        # A separate statement sees image writes that committed before we acquired the row lock.
        result = self.connection.execute(
            "DELETE FROM generation_images WHERE generation_id = ANY(%s)", (generation_ids,)
        )
        return result.rowcount
