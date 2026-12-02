from contextlib import nullcontext
from datetime import date
from decimal import Decimal
from uuid import uuid4

import pytest
from app.copilot.repository import GenerationRepository
from app.core.errors import AiError
from app.orchestration.crypto import ResultCipher
from app.usage.images import NeuronReservation


class FakeConnection:
    def __init__(self, *responses):
        self.responses = iter(responses)
        self.statements = []

    def cursor(self, *, row_factory):
        return nullcontext(self)

    def transaction(self):
        return nullcontext()

    def execute(self, query, params):
        self.statements.append((" ".join(query.split()), params))
        self.response = next(self.responses)
        return self

    def fetchone(self):
        return self.response

    def fetchall(self):
        return self.response

    @property
    def rowcount(self):
        return self.response


@pytest.fixture
def cipher():
    return ResultCipher(bytes(range(32)))


def test_input_and_result_are_encrypted_and_bound_to_generation(cipher):
    generation_id = uuid4()
    entry = {"id": generation_id, "version": 1, "status": "QUEUED"}
    done = {"id": generation_id, "version": 3, "status": "SUCCEEDED"}
    connection = FakeConnection(entry, entry, done)
    repo = GenerationRepository(connection, cipher)
    brief = {
        "brief": "private draft",
        "constraints": {"city": "Hà Nội"},
        "locale": "vi",
        "timezone": "Asia/Ho_Chi_Minh",
    }
    result = {"artifact": {"description": "generated text"}, "missingFields": []}

    assert repo.create(
        generation_id, requester_ref="organizer", generation_type="DESCRIPTION", input_payload=brief
    ) == entry
    assert repo.get(generation_id) == entry
    assert repo.cas_update(
        generation_id, 2, status="SUCCEEDED", fencing_token=1, result=result
    ) == done

    stored_input = connection.statements[0][1][4]
    stored_result = connection.statements[2][1][1]
    assert b"private draft" not in stored_input
    assert b"generated text" not in stored_result
    reader = GenerationRepository(FakeConnection((stored_input,), (stored_result,)), cipher)
    assert reader.read_input(generation_id) == brief
    assert reader.read_result(generation_id) == result
    with pytest.raises(ValueError, match="does not decrypt"):
        cipher.decrypt(uuid4(), stored_result)


def test_stale_cas_returns_version_conflict(cipher):
    generation_id = uuid4()
    connection = FakeConnection(None)
    repo = GenerationRepository(connection, cipher)
    with pytest.raises(AiError) as conflict:
        repo.cas_update(generation_id, 1, status="CANCELLED")
    assert (conflict.value.code, conflict.value.http_status) == ("VERSION_CONFLICT", 409)
    query, params = connection.statements[0]
    assert "WHERE id = %s AND version = %s" in query
    assert params[-2:] == (generation_id, 1)


def test_claim_bumps_fence_and_provider_marker_requires_current_lease(cipher):
    generation_id = uuid4()
    connection = FakeConnection({"id": generation_id, "fencing_token": 2}, 0, 1)
    repo = GenerationRepository(connection, cipher)
    assert repo.claim("worker", lease_seconds=30)["fencing_token"] == 2
    query, params = connection.statements[0]
    assert "FOR UPDATE SKIP LOCKED" in query
    assert "fencing_token = fencing_token + 1" in query
    assert params == ("worker", 30)
    assert not repo.mark_provider_call_started(generation_id, 1)
    assert repo.mark_provider_call_started(generation_id, 2)
    query, params = connection.statements[2]
    assert "fencing_token = %s AND lease_until > now()" in query
    assert "provider_call_started_at IS NULL" in query
    assert params == (generation_id, 2)


def test_cancel_and_expiry_remove_payloads_and_images(cipher):
    cancelled, expired, image = uuid4(), uuid4(), uuid4()
    connection = FakeConnection(
        1, {"id": cancelled, "status": "CANCELLED"}, 1,
        [(expired, "DESCRIPTION", "RUNNING", None, b"input")], 1, [],
    )
    repo = GenerationRepository(connection, cipher)
    assert repo.store_image(
        cancelled, 3, image_id=image, mime_type="image/png", width=64, height=64, data=b"image"
    )
    assert repo.cas_update(cancelled, 2, status="CANCELLED")["purged_image_count"] == 1
    assert repo.purge_expired(limit=10) == 1
    assert repo.purge_expired(limit=10) == 0
    assert "fencing_token = %s" in connection.statements[0][0]
    assert connection.statements[0][1] == (cancelled, 3, image, "image/png", 64, 64, b"image")
    assert "encrypted_input = CASE WHEN %s THEN ''::bytea" in connection.statements[1][0]
    assert connection.statements[1][1][1:3] == (None, True)
    purge, params = connection.statements[3]
    assert params == (10,)
    assert "generation.expires_at <= now()" in purge
    assert "octet_length(generation.encrypted_input) > 0" in purge
    assert "OR generation.encrypted_result IS NOT NULL" in purge
    assert (
        "OR EXISTS ( SELECT 1 FROM generation_images WHERE generation_id = generation.id )"
        in purge
    )
    active = "CASE WHEN generation_artifacts.status IN ('QUEUED', 'RUNNING') THEN"
    assert f"status = {active} 'EXPIRED' ELSE generation_artifacts.status END" in purge
    assert f"version = version + {active} 1 ELSE 0 END" in purge
    assert "encrypted_input = ''::bytea, encrypted_result = NULL" in purge
    assert "lease_owner = NULL, lease_until = NULL" in purge
    assert connection.statements[5:] == [(purge, (10,))]
    for index, generation_id in ((2, cancelled), (4, expired)):
        assert connection.statements[index] == (
            "DELETE FROM generation_images WHERE generation_id = ANY(%s)", ([generation_id],)
        )


@pytest.mark.parametrize("status,started,expected", [
    ("QUEUED", None, True), ("RUNNING", None, True),
    ("RUNNING", "started", False), ("FAILED", None, False),
    ("CANCELLED", None, False), ("SUCCEEDED", "started", False),
])
def test_expiry_releases_only_unused_admission_once_on_its_original_utc_day(
    cipher, monkeypatch, status, started, expected,
):
    generation_id = uuid4()
    hold = NeuronReservation(date(2026, 11, 28), Decimal("625.2"), Decimal(9900))
    encrypted = cipher.encrypt(generation_id, {"_neuronReservation": {
        "day": str(hold.day), "amount": str(hold.amount), "cap": str(hold.cap),
    }})
    connection = FakeConnection([(generation_id, "BANNER", status, started, encrypted)], 1, [])
    released = []
    monkeypatch.setattr("app.usage.images.release_neurons", lambda conn, value: released.append(value))
    repo = GenerationRepository(connection, cipher)
    assert repo.purge_expired() == 1
    assert repo.purge_expired() == 0
    assert released == ([hold] if expected else [])
    assert "RETURNING candidates.id, candidates.type, candidates.status" in connection.statements[0][0]


@pytest.mark.parametrize("blob", ["rotated-key", b"corrupt", b"\x01" + b"\x00" * 40])
def test_expiry_purges_even_when_an_admission_hold_no_longer_decrypts(cipher, monkeypatch, caplog, blob):
    generation_id = uuid4()
    if blob == "rotated-key":
        # Written before AI_RESULT_ENCRYPTION_KEY changed: a valid payload under another key.
        blob = ResultCipher(bytes(range(1, 33))).encrypt(generation_id, {"_neuronReservation": {
            "day": "2026-11-28", "amount": "625.2", "cap": "9900",
        }})
    connection = FakeConnection([(generation_id, "BANNER", "QUEUED", None, blob)], 1, [])
    released = []
    monkeypatch.setattr("app.usage.images.release_neurons", lambda conn, value: released.append(value))
    repo = GenerationRepository(connection, cipher)
    with caplog.at_level("WARNING"):
        assert repo.purge_expired() == 1
    assert released == []
    assert connection.statements[1] == (
        "DELETE FROM generation_images WHERE generation_id = ANY(%s)", ([generation_id],)
    )
    assert str(generation_id) in caplog.text and "decrypt" in caplog.text
