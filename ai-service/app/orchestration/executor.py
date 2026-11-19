"""Run executor: the job handler the BE-15 worker calls for every claimed run.

Order per execution attempt (API Contract §8, Business §15/§16):
  load run -> checkpoint -> context -> quota admit -> pin prompt/provider/model/pricing (first
  execution only; Business spec line 248) -> for the original call and at most one repair:
  checkpoint -> reserve budget -> provider call (no DB transaction held) -> settle real usage
  -> complete: encrypted answer + SUCCEEDED in the queue's fenced terminal transaction.

Failures are raised as ProviderError so the worker applies its policy: transient ones are retried
(at most 2, backoff inside the deadline), permanent ones end FAILED; cancellation and deadline win
at every checkpoint and again under the row lock at persist time. Logs carry ids only.
"""

import asyncio
import inspect
import logging
from collections.abc import Callable
from dataclasses import dataclass, replace
from datetime import UTC, datetime, timedelta
from typing import Any, Protocol
from uuid import UUID

from app.config import Settings
from app.integrations.event_access import EventAccessClient
from app.knowledge.answer import INSUFFICIENT, OUTPUT_SCHEMA, build_rag_messages, parse_answer
from app.knowledge.retrieval import budgeted_embedding, retrieve
from app.orchestration.chat_context import ChatContext
from app.orchestration.crypto import ResultCipher
from app.orchestration.outbox import write_answer
from app.persistence.db import serializable, transaction
from app.providers.base import GenerationBudget, GenerationResult, ModelConfig, Usage
from app.providers.errors import (
    OutputInvalidError,
    PermanentProviderError,
    ProviderError,
    TransientProviderError,
)
from app.providers.factory import get_inference_provider
from app.security.service_token_client import ServiceTokenClient
from app.usage import budget, quota
from app.usage.pricing import BudgetUnavailable, Pricing

log = logging.getLogger(__name__)

SYSTEM_PROMPT = "system"
CHAT_MAX_OUTPUT_TOKENS = 1200  # Business §16: Chat output budget
MAX_INPUT_TOKENS = 12000  # Business §16: context budget per run
RESERVATION_GRACE = timedelta(minutes=2)  # a held reservation outlives the run deadline a bit
REPAIR_INSTRUCTION = (
    "Your previous reply could not be used because it was empty, cut off or malformed. "
    "Reply again with a complete, concise answer."
)


@dataclass(frozen=True)
class Run:
    id: UUID
    requester_ref: str
    organization_ref: str | None
    feature: str
    deadline_at: datetime
    prompt_version_id: UUID | None
    provider: str | None
    model: str | None
    pricing_version: str | None
    source_message_id: UUID | None = None
    authorization_mode: str = "PUBLIC_RAG"
    context_refs: list | None = None


class ContextSource(Protocol):
    def messages(self, run: Run) -> Any:
        """User-side messages for the run. Their content is untrusted data, never instructions."""


class NoContextSource:
    """Fail closed when no Chat context source is configured."""

    def messages(self, run: Run) -> list[dict[str, Any]]:
        raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")


def choose_provider(settings: Settings) -> str:
    """The provider a NEW run is pinned to: AI_PROVIDER, else the first of AI_INFERENCE_PROVIDERS
    that has a key (the same rule as the provider factory)."""
    configured = settings.ai_provider or settings.ai_inference_providers
    for name in (n.strip() for n in configured.split(",")):
        key = settings.deepseek_api_key if name == "deepseek" else settings.gemini_api_key
        if name in {"deepseek", "gemini"} and key.reveal().strip():
            return name
    raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")


def model_for(settings: Settings, provider: str) -> str:
    return settings.ai_model or (
        settings.deepseek_model if provider == "deepseek" else settings.gemini_model
    )


def provider_named(settings: Settings, provider: str):
    """Build exactly the pinned provider; a retry never falls back to another one."""
    return get_inference_provider(replace(settings, ai_provider=provider))


def estimate_input_tokens(messages: list[dict[str, Any]]) -> int:
    """Conservative upper bound: no tokenizer emits fewer than one byte per token on text."""
    total = 64
    for message in messages:
        total += 16 + len(str(message.get("content") or "").encode("utf-8"))
    return total


def usage_for_settlement(usage: Usage | None) -> dict | None:
    """Disjoint counts for budget.settle. Both adapters report output INCLUDING reasoning; the
    budget prices them separately. Anything not fully reported settles as 'unreported'."""
    if usage is None or not usage.reported or usage.reasoning_tokens is None:
        return None
    output = usage.output_tokens - usage.reasoning_tokens
    if output < 0:
        return None
    return {"input_tokens": usage.input_tokens, "output_tokens": output,
            "reasoning_tokens": usage.reasoning_tokens,
            **({"cached_input_tokens": usage.cached_input_tokens}
               if usage.cached_input_tokens is not None else {})}


class Executor:
    def __init__(self, pool, settings: Settings, registry, pricing: Pricing | None,
                 cipher: ResultCipher, context: ContextSource,
                 provider_for: Callable[[str], Any] | None = None,
                 clock: Callable[[], datetime] | None = None):
        self.pool, self.settings, self.registry = pool, settings, registry
        self.pricing, self.cipher, self.context = pricing, cipher, context
        self.provider_for = provider_for or (lambda name: provider_named(settings, name))
        self.clock = clock or (lambda: datetime.now(UTC))

    async def __call__(self, ctx) -> None:
        job = ctx.job
        run = await asyncio.to_thread(self._load, job.run_id)
        await ctx.checkpoint()
        context = self.context.messages(run)
        if inspect.isawaitable(context):
            context = await context
        user_messages = context.messages if isinstance(context, ChatContext) else context
        await asyncio.to_thread(self._admit, run)
        run = await asyncio.to_thread(self._pin, run)
        prompt = self.registry.lookup(run.prompt_version_id)
        rag = self.settings.ai_rag_enabled and run.feature != "LOCAL_SMOKE"
        chunks, revision = [], None
        if rag:
            if (not isinstance(context, ChatContext)
                    or context.context_refs != (run.context_refs or [])):
                raise PermanentProviderError("AI_CONTEXT_REVOKED")
            question = next((m["content"] for m in reversed(user_messages)
                             if m["role"] == "user"), None)
            if not question:
                raise PermanentProviderError("AI_INPUT_INVALID")
            events = EventAccessClient(self.settings, ServiceTokenClient(self.settings))
            result = await retrieve(
                self.pool, self.settings, events, question, context.context_refs,
                run.authorization_mode, self.clock(), run.id,
                lambda run_id, query: budgeted_embedding(
                    self.pool, self.settings, self.pricing, run_id, query, run.requester_ref,
                    run.organization_ref, self.settings.ai_org_cost_limit))
            if result.embedding_failure_reason:
                raise PermanentProviderError(result.embedding_failure_reason)
            chunks, revision = result.chunks[:6], result.event_revision
            if not chunks:
                await ctx.complete(self._writer(run, INSUFFICIENT, "INSUFFICIENT_EVIDENCE",
                                                [], [], []))
                return
            event_context = any(ref.get("type") == "EVENT" for ref in context.context_refs)
            messages = build_rag_messages(prompt, chunks, user_messages, event_context)
        else:
            messages = [{"role": "system", "content": prompt}, *user_messages]
        if estimate_input_tokens(messages) > MAX_INPUT_TOKENS * 4:
            raise PermanentProviderError("AI_INPUT_INVALID")
        provider = self.provider_for(run.provider)
        for call_no in (1, 2):  # the original call and at most one repair (Business §16)
            await ctx.checkpoint()
            try:
                if rag:
                    result = await self._call(job, run, provider, messages, call_no, OUTPUT_SCHEMA)
                else:
                    result = await self._call(job, run, provider, messages, call_no)
                if rag:
                    outcome, answer, citations, refs, selected = parse_answer(
                        result.text, chunks, revision, prompt)
            except OutputInvalidError:
                if call_no == 2:
                    raise
                messages = [*messages, {"role": "user", "content": REPAIR_INSTRUCTION}]
                if rag and estimate_input_tokens(messages) > MAX_INPUT_TOKENS:
                    raise OutputInvalidError() from None
                continue
            if not rag:
                answer = (result.text or "").strip()
                outcome, citations, refs, selected = "ANSWERED", [], [], []
            if not answer:  # adapters already refuse this; never persist an empty answer
                raise OutputInvalidError(result.usage)
            if rag and any(row[5] == "EVENT_PUBLIC" for row in selected):
                try:
                    decision = await events.read_public(next(row[6] for row in selected
                                                              if row[5] == "EVENT_PUBLIC"))
                    if not decision.allowed or decision.revision != revision:
                        raise ValueError
                except Exception:
                    raise PermanentProviderError("AI_CONTEXT_REVOKED") from None
            await ctx.complete(self._writer(run, answer, outcome, citations, refs, selected))
            return

    def _writer(self, run: Run, answer: str, outcome: str, citations: list, refs: list,
                chunks: list):
        return lambda conn: write_answer(conn, self.cipher, run.id, answer,
                                         self.settings.ai_result_retention_days,
                                         outcome, citations, refs, chunks,
                                         self.settings.ai_embedding_index_version,
                                         self.settings.gemini_embedding_model)

    # --- steps (each a short transaction; none is open during the provider call) -------------

    def _load(self, run_id: UUID) -> Run:
        with transaction(self.pool) as conn:
            row = conn.execute(
                "SELECT id, requester_ref, organization_ref, feature, deadline_at, "
                "prompt_version_id, provider, model, pricing_version, source_message_id, "
                "authorization_mode, context_refs "
                "FROM ai_runs WHERE id = %s",
                (run_id,),
            ).fetchone()
        if row is None:
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
        return Run(*row)

    def _admit(self, run: Run) -> None:
        decision = serializable(self.pool, lambda conn: quota.admit(
            conn, run_id=run.id, requester_ref=run.requester_ref,
            daily=self.settings.ai_quota_daily, per_minute=self.settings.ai_quota_per_minute,
            per_user_concurrency=self.settings.ai_quota_concurrent_per_user,
            pool_size=self.settings.ai_worker_concurrency))
        if decision.allowed:
            return
        if decision.code == "AI_CONCURRENCY_LIMIT":
            raise TransientProviderError(decision.code, retry_after=decision.retry_after)
        raise PermanentProviderError(decision.code or "AI_QUOTA_EXCEEDED")

    def _pin(self, run: Run) -> Run:
        """Pin prompt version, provider, model and pricing version at the first execution; later
        attempts reuse exactly what was stored (AI_PROMPT_ACTIVE is not consulted again)."""
        if run.prompt_version_id is not None:
            return run
        provider = choose_provider(self.settings)
        model = model_for(self.settings, provider)
        price = self._price(provider, model)
        prompt_name = SYSTEM_PROMPT if run.feature == "LOCAL_SMOKE" else "chat"
        prompt_version_id, _ = self.registry.pin_for_run(prompt_name)
        with transaction(self.pool) as conn:
            if prompt_name == "chat" and not self.settings.ai_rag_enabled:
                prompt_version_id = conn.execute(
                    "SELECT id FROM prompt_versions WHERE name='chat' AND version='v3'"
                ).fetchone()[0]
            conn.execute(
                "UPDATE ai_runs SET prompt_version_id = %s, provider = %s, model = %s, "
                "pricing_version = %s, updated_at = now() "
                "WHERE id = %s AND status = 'RUNNING' AND prompt_version_id IS NULL",
                (prompt_version_id, provider, model, price.version, run.id),
            )
        pinned = self._load(run.id)
        if pinned.prompt_version_id is None:
            raise PermanentProviderError("AI_PROVIDER_UNAVAILABLE")
        return pinned

    def _price(self, provider: str, model: str):
        if self.pricing is None:
            raise PermanentProviderError("AI_BUDGET_UNAVAILABLE")
        try:
            return self.pricing.resolve(provider, model, self.clock())
        except BudgetUnavailable:
            raise PermanentProviderError("AI_BUDGET_UNAVAILABLE") from None

    async def _call(self, job, run: Run, provider, messages, call_no: int,
                    output_schema=None) -> GenerationResult:
        price = self._price(run.provider, run.model)
        if run.pricing_version and price.version != run.pricing_version:
            # Pricing config was replaced mid-run; the pinned version no longer resolves.
            raise PermanentProviderError("AI_BUDGET_UNAVAILABLE")
        max_output = CHAT_MAX_OUTPUT_TOKENS
        amount = price.cost(input_tokens=estimate_input_tokens(messages),
                            output_tokens=max_output, reasoning_tokens=max_output)
        reservation = await asyncio.to_thread(self._reserve, run, amount)
        thinking = self.settings.ai_thinking_mode.strip().lower() in {"enabled", "on", "true",
                                                                      "high"}
        try:
            result = await asyncio.to_thread(
                provider.generate, messages, None, output_schema, run.deadline_at,
                GenerationBudget(max_output), ModelConfig(run.model, thinking),
            )
        except OutputInvalidError as exc:  # answered and billed, but unusable
            await asyncio.to_thread(self._settle, job, run, price, reservation, exc.usage,
                                    call_no)
            raise
        except TransientProviderError as exc:
            if exc.code == "AI_TIMEOUT":
                # The provider may have billed a request we never saw finish: keep the
                # conservative reservation held as 'unreported' instead of settling at zero.
                await asyncio.to_thread(self._settle, job, run, price, reservation, None,
                                        call_no)
            else:
                await asyncio.to_thread(self._release, reservation)
            raise
        except ProviderError:
            await asyncio.to_thread(self._release, reservation)
            raise
        await asyncio.to_thread(self._settle, job, run, price, reservation, result.usage,
                                call_no)
        return result

    def _reserve(self, run: Run, amount) -> UUID:
        try:
            return serializable(self.pool, lambda conn: budget.reserve(
                conn, run_id=run.id, requester_ref=run.requester_ref,
                organization_ref=run.organization_ref, feature=run.feature, amount=amount,
                expires_at=run.deadline_at + RESERVATION_GRACE,
                daily_limit=self.settings.ai_daily_cost_limit,
                organization_limit=self.settings.ai_org_cost_limit, now=self.clock()))
        except (BudgetUnavailable, ValueError):
            raise PermanentProviderError("AI_BUDGET_UNAVAILABLE") from None

    def _settle(self, job, run: Run, price, reservation: UUID, usage: Usage | None,
                call_no: int) -> None:
        ref = (usage.provider_request_ref if usage and usage.provider_request_ref
               else f"unreferenced:{run.id}:{job.execution_attempt}:{call_no}")
        try:
            serializable(self.pool, lambda conn: budget.settle(
                conn, reservation_id=reservation, provider_request_ref=ref,
                execution_attempt=job.execution_attempt, price=price,
                usage=usage_for_settlement(usage)))
        except BudgetUnavailable:
            log.error("usage settlement failed run_id=%s job_id=%s correlationId=%s",
                      run.id, run.id, job.correlation_id)
            raise PermanentProviderError("AI_BUDGET_UNAVAILABLE") from None

    def _release(self, reservation: UUID) -> None:
        serializable(self.pool, lambda conn: budget.release(conn, reservation))
