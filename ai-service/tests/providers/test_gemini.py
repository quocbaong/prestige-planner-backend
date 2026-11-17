import json
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import httpx
import pytest
from app.config import Secret
from app.providers.base import GenerationBudget, ModelConfig
from app.providers.errors import (
    OutputInvalidError,
    PermanentProviderError,
    TransientProviderError,
)
from app.providers.gemini import GeminiProvider


def provider(handler):
    return GeminiProvider(
        base_url="https://generativelanguage.googleapis.com",
        api_key=Secret("key-secret"),
        transport=httpx.MockTransport(handler),
    )


def generate(client):
    return client.generate(
        [{"role": "user", "content": "private text"}],
        None,
        None,
        datetime.now(UTC) + timedelta(seconds=5),
        GenerationBudget(50),
        ModelConfig("test-model"),
    )


def test_generate_request_and_usage():
    def handler(request):
        assert request.url.path == "/v1beta/models/test-model:generateContent"
        assert request.headers["x-goog-api-key"] == "key-secret"
        assert json.loads(request.content)["contents"][0]["parts"][0]["text"] == "private text"
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {"finishReason": "STOP", "content": {"parts": [{"text": "answer"}]}}
                ],
                "usageMetadata": {
                    "promptTokenCount": 10,
                    "candidatesTokenCount": 5,
                    "thoughtsTokenCount": 2,
                },
            },
        )

    result = generate(provider(handler))
    assert result.text == "answer"
    assert (
        result.usage.input_tokens,
        result.usage.output_tokens,
        result.usage.reasoning_tokens,
    ) == (10, 7, 2)


@pytest.mark.parametrize(
    "status,error,code",
    [
        (429, TransientProviderError, "AI_PROVIDER_UNAVAILABLE"),
        (500, TransientProviderError, "AI_PROVIDER_UNAVAILABLE"),
        (401, PermanentProviderError, "AI_PROVIDER_UNAVAILABLE"),
        (400, PermanentProviderError, "AI_OUTPUT_INVALID"),
        (200, PermanentProviderError, "AI_OUTPUT_INVALID"),
    ],
)
def test_errors_are_safe(status, error, code, caplog):
    client = provider(lambda request: httpx.Response(status, text="key-secret private text"))
    with pytest.raises(error) as exc:
        generate(client)
    assert exc.value.code == code
    assert "key-secret" not in str(exc.value) + caplog.text
    assert "private text" not in str(exc.value) + caplog.text


def test_timeout_is_safe(caplog):
    def handler(request):
        raise httpx.ReadTimeout("key-secret private text", request=request)

    with pytest.raises(TransientProviderError) as exc:
        generate(provider(handler))
    assert exc.value.code == "AI_TIMEOUT"
    assert "key-secret" not in str(exc.value) + caplog.text
    assert "private text" not in str(exc.value) + caplog.text


def test_embedding_dimensions_and_identity():
    config = SimpleNamespace(model="embedding-model", dimensions=2)

    def handler(request):
        assert json.loads(request.content)["outputDimensionality"] == 2
        return httpx.Response(200, json={"embedding": {"values": [0.1, 0.2]}})

    result = provider(handler).embed(["private text"], config)
    assert (result.model, result.dimensions, result.version, result.vectors) == (
        "embedding-model",
        2,
        "embedding-model",
        [[0.1, 0.2]],
    )
    with pytest.raises(PermanentProviderError) as exc:
        provider(lambda request: httpx.Response(200, json={"embedding": {"values": [0.1]}})).embed(
            ["x"], config
        )
    assert exc.value.code == "AI_OUTPUT_INVALID"


def test_tool_round_trip_preserves_signature_and_thinking():
    requests = []
    part = {"functionCall": {"id": "call-1", "name": "lookup", "args": {"x": 1}},
            "thoughtSignature": "opaque"}

    def handler(request):
        requests.append(json.loads(request.content))
        parts = [part] if len(requests) == 1 else [{"text": "done"}]
        return httpx.Response(200, json={"candidates": [{"finishReason": "STOP",
                                                        "content": {"parts": parts}}]})

    client = provider(handler)
    messages = [{"role": "user", "content": "question"}]
    tools = [{"type": "function", "function": {"name": "lookup", "parameters": {
        "type": "object", "properties": {"x": {"type": "integer"}}}}}]
    args = (tools, None, datetime.now(UTC) + timedelta(seconds=5), GenerationBudget(50),
            ModelConfig("test-model", thinking=True))
    result = client.generate(messages, *args)
    assert result.tool_calls[0]["function"]["name"] == "lookup"
    messages.extend([
        {"role": "assistant", "content": result.text, "tool_calls": result.tool_calls,
         "reasoning_content": result.reasoning_content},
        {"role": "tool", "tool_call_id": "call-1", "content": '{"value": 2}'},
    ])
    assert client.generate(messages, *args).text == "done"
    assert requests[0]["generationConfig"]["thinkingConfig"] == {"thinkingLevel": "HIGH"}
    assert requests[0]["tools"][0]["functionDeclarations"][0]["name"] == "lookup"
    assert requests[1]["contents"][1]["parts"] == [part]
    assert requests[1]["contents"][2]["parts"][0]["functionResponse"] == {
        "name": "lookup", "id": "call-1", "response": {"value": 2}}



def test_invalid_output_still_carries_billed_usage():
    """Truncated output is billed: usage (output including thoughts) reaches the caller."""
    body = {
        "responseId": "billed",
        "candidates": [{"finishReason": "MAX_TOKENS", "content": {"parts": [{"text": "half"}]}}],
        "usageMetadata": {"promptTokenCount": 7, "candidatesTokenCount": 5,
                          "thoughtsTokenCount": 4},
    }
    with pytest.raises(OutputInvalidError) as exc:
        generate(provider(lambda _: httpx.Response(200, json=body)))
    usage = exc.value.usage
    assert (usage.input_tokens, usage.output_tokens, usage.reasoning_tokens) == (7, 9, 4)
    assert usage.provider_request_ref == "billed"
    assert "half" not in repr(exc.value.__dict__)
