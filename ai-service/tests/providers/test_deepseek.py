from datetime import UTC, datetime, timedelta

import httpx
import pytest
from app.config import Secret
from app.providers.base import GenerationBudget, ModelConfig
from app.providers.deepseek import DeepSeekProvider
from app.providers.errors import OutputInvalidError, ProviderError


def test_success():
    transport = httpx.MockTransport(lambda _: httpx.Response(200, json={
        "id": "ref", "choices": [{"finish_reason": "stop", "message": {"content": "ok"}}],
        "usage": {"prompt_tokens": 5, "completion_tokens": 2},
    }))
    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                transport=transport)
    result = provider.generate([], None, None, datetime.now(UTC) + timedelta(seconds=1),
                               GenerationBudget(5), ModelConfig("test-model"))
    assert result.usage.provider_request_ref == "ref"
    assert result.usage.input_tokens == 5


@pytest.mark.parametrize("status", [429, 500, 503, 401, 403])
def test_errors(status):
    transport = httpx.MockTransport(lambda _: httpx.Response(status, headers={"Retry-After": "2"}))
    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                transport=transport)
    with pytest.raises(ProviderError) as exc:
        provider.generate([], None, None, datetime.now(UTC) + timedelta(seconds=1),
                          GenerationBudget(5), ModelConfig("test-model"))
    assert exc.value.retryable == (status >= 500 or status == 429)
    if exc.value.retryable:
        assert exc.value.retry_after == 2


@pytest.mark.parametrize("content,finish", [("", "stop"), ("bad", "stop"), ("{}", "length")])
def test_invalid_json(content, finish):
    transport = httpx.MockTransport(lambda _: httpx.Response(200, json={
        "choices": [{"finish_reason": finish, "message": {"content": content}}],
    }))
    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                transport=transport)
    with pytest.raises(ProviderError, match="AI_OUTPUT_INVALID"):
        provider.generate([], None, {}, datetime.now(UTC) + timedelta(seconds=1),
                          GenerationBudget(5), ModelConfig("test-model"))


def test_timeout_and_secrets(caplog):
    def handler(request):
        assert request.extensions["timeout"]["read"] <= 0.5
        raise httpx.ReadTimeout("private prompt secret key", request=request)

    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("secret key"),
                                transport=httpx.MockTransport(handler))
    with pytest.raises(ProviderError) as exc:
        provider.generate([{"role": "user", "content": "private prompt"}], None, None,
                          datetime.now(UTC) + timedelta(seconds=0.5),
                          GenerationBudget(5), ModelConfig("test-model"))
    assert exc.value.code == "AI_TIMEOUT" and exc.value.retryable
    assert "secret key" not in str(exc.value) + caplog.text
    assert "private prompt" not in str(exc.value) + caplog.text


def test_malformed_response_and_unreported_usage():
    def generate(transport):
        provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                    transport=transport)
        return provider.generate([], None, None, datetime.now(UTC) + timedelta(seconds=1),
                                 GenerationBudget(5), ModelConfig("test-model"))

    with pytest.raises(ProviderError, match="AI_OUTPUT_INVALID"):
        generate(httpx.MockTransport(lambda _: httpx.Response(200, text="invalid")))
    result = generate(httpx.MockTransport(lambda _: httpx.Response(200, json={
        "choices": [{"finish_reason": "stop", "message": {"content": "ok"}}],
    })))
    assert not result.usage.reported
    assert result.usage.input_tokens is None and result.usage.output_tokens is None


def test_invalid_output_still_carries_billed_usage():
    """A truncated answer is billed: the usage must reach the caller, the content must not."""
    transport = httpx.MockTransport(lambda _: httpx.Response(200, json={
        "id": "billed", "choices": [{"finish_reason": "length", "message": {"content": "half"}}],
        "usage": {"prompt_tokens": 7, "completion_tokens": 9,
                  "completion_tokens_details": {"reasoning_tokens": 4}},
    }))
    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                transport=transport)
    with pytest.raises(OutputInvalidError) as exc:
        provider.generate([], None, None, datetime.now(UTC) + timedelta(seconds=1),
                          GenerationBudget(5), ModelConfig("test-model"))
    usage = exc.value.usage
    assert (usage.input_tokens, usage.output_tokens, usage.reasoning_tokens) == (7, 9, 4)
    assert usage.provider_request_ref == "billed"
    assert "half" not in repr(exc.value.__dict__)


def test_non_thinking_usage_reports_zero_reasoning():
    transport = httpx.MockTransport(lambda _: httpx.Response(200, json={
        "id": "r", "choices": [{"finish_reason": "stop", "message": {"content": "ok"}}],
        "usage": {"prompt_tokens": 5, "completion_tokens": 2},
    }))
    provider = DeepSeekProvider(base_url="https://api.deepseek.com", api_key=Secret("key"),
                                transport=transport)
    result = provider.generate([], None, None, datetime.now(UTC) + timedelta(seconds=1),
                               GenerationBudget(5), ModelConfig("test-model"))
    assert result.usage.reasoning_tokens == 0 and result.usage.reported


def test_cache_hit_usage_reaches_settlement():
    from app.orchestration.executor import usage_for_settlement
    from app.providers.deepseek import _usage

    usage = _usage({"usage": {"prompt_tokens": 100, "completion_tokens": 10,
                              "prompt_cache_hit_tokens": 75}})
    assert usage_for_settlement(usage) == {"input_tokens": 100, "output_tokens": 10,
                                           "reasoning_tokens": 0, "cached_input_tokens": 75}
