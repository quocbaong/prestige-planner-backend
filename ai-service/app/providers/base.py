"""Provider-neutral inference and embedding contracts."""

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Protocol


@dataclass(frozen=True, slots=True)
class Usage:
    input_tokens: int | None = None
    output_tokens: int | None = None
    reasoning_tokens: int | None = None
    provider_request_ref: str | None = None
    cached_input_tokens: int | None = None

    @property
    def reported(self) -> bool:
        return self.input_tokens is not None and self.output_tokens is not None


@dataclass(frozen=True, slots=True)
class GenerationResult:
    text: str | None
    tool_calls: list[dict[str, Any]]
    finish_reason: str
    usage: Usage
    # Required only for a subsequent thinking-mode tool turn; never persist or log.
    reasoning_content: str | None = field(default=None, repr=False)
    raw: None = None


@dataclass(frozen=True, slots=True)
class EmbeddingResult:
    vectors: list[list[float]]
    model: str
    dimensions: int
    version: str
    usage: Usage


@dataclass(frozen=True, slots=True)
class GenerationBudget:
    max_output_tokens: int


@dataclass(frozen=True, slots=True)
class ModelConfig:
    model: str
    thinking: bool = False


class InferenceProvider(Protocol):
    def generate(
        self, messages: list[dict[str, Any]], tools: list[dict[str, Any]] | None,
        output_schema: dict[str, Any] | None, deadline: datetime,
        budget: GenerationBudget, model_config: ModelConfig,
    ) -> GenerationResult: ...


class EmbeddingProvider(Protocol):
    def embed(self, texts: list[str], embedding_config: Any) -> EmbeddingResult: ...
