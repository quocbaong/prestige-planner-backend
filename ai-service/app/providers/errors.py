"""Safe, normalized provider failures; upstream content is never included."""


class ProviderError(Exception):
    def __init__(self, code: str, *, retryable: bool, retry_after: float | None = None):
        super().__init__(code)
        self.code = code
        self.retryable = retryable
        self.retry_after = retry_after


class TransientProviderError(ProviderError):
    def __init__(self, code: str, *, retry_after: float | None = None):
        super().__init__(code, retryable=True, retry_after=retry_after)


class PermanentProviderError(ProviderError):
    def __init__(self, code: str):
        super().__init__(code, retryable=False)


class OutputInvalidError(PermanentProviderError):
    """The provider answered (and billed) but the output is unusable: truncated, filtered, empty or
    not the requested JSON. Carries the provider's usage so the caller can settle real cost. The
    unusable content itself is deliberately NOT attached, so it can never reach a log."""

    def __init__(self, usage=None, *, reason="invalid_output"):
        super().__init__("AI_OUTPUT_INVALID")
        self.usage = usage
        self.reason = reason if reason in {
            "token_limit", "invalid_json", "invalid_schema", "filtered",
        } else "invalid_output"


class NotSupported(PermanentProviderError):
    def __init__(self):
        super().__init__("AI_PROVIDER_UNAVAILABLE")
