# Chat API

The public REST base path is `/api/v1/chat`. Unless stated otherwise, requests require `Authorization: Bearer <access-token>`. Conversation operations require an active participant; Admin operations require a JWT role of `ADMIN` or `ROLE_ADMIN`. The Socket.IO path is `/api/v1/chat/socket`.

Conversation, participant and message database fields use snake_case. PostgreSQL `BIGINT` values such as `seq` and `last_read_seq` are returned as decimal strings. API wrapper fields such as `warningCode` use camelCase. Errors have the shape `{ "code": "...", "message": "...", "correlationId": "...", "details": [] }`.

## AI_CHAT

The [AI Chat OpenAPI contract](../ai-service/contracts/ai-chat.openapi.json) defines the wire schemas. AI conversations have one owner (ATTENDEE or ORGANIZER); the assistant is a server-owned virtual actor, not a participant. P2 uses server-bound `PUBLIC_RAG` authorization and no personal tools.

* `POST /ai/conversations` takes `Idempotency-Key` and `{ "context": { "type": "EVENT", "eventId": "<event-id>" }, "locale": "vi-VN" }`; both fields are optional, locale defaults to `vi-VN` and also accepts `en-US`. Returns the conversation projection with 201, or 200 on replay. `GET /conversations?type=AI_CHAT` lists the caller's AI conversations; omitted type defaults to `HUMAN_CHAT`.
* `POST /conversations/{id}/messages` accepts `{clientMessageId,kind:"TEXT",body}` (1–4000 Unicode characters after trimming), derives identity and role from authentication, and returns 201 or replay 200 `{message,aiRun,correlationId}`. Clients cannot submit sender role or assistant payload. Chat message fields stay snake_case and seq remains a decimal string. See the [full success fixture](../ai-service/contracts/ai-send-success.example.json).
* Detail `GET /conversations/{id}` adds `activeAiRun: RunProjection|null`. History `GET /conversations/{id}/messages` retains pagination and adds `aiTurn:{id,currentRun,acceptedMessageId}` to each AI user message, including terminal failed, cancelled or expired turns. Assistant messages carry a versioned AI answer payload. Current access is checked before delivery; revoked content keeps ID and seq but has null body and payload and `contentStatus:"REDACTED"`.
* `POST /ai/conversations/{id}/archive` takes an idempotency key and `{expectedVersion}`; it returns 200, or 409 for an active turn. `GET /conversations/{id}/ai-runs/{runId}` returns its projection, or 404 for an unrelated or unauthorized run. `POST /conversations/{id}/ai-runs/{runId}/retry` takes a key and `{expectedVersion}` and returns 202 for a new attempt only for retryable FAILED/EXPIRED runs, with `Location: /api/v1/chat/conversations/{id}/ai-runs/{newRunId}` (a host-free path to the new run's public GET; replay returns the same Location). `POST /conversations/{id}/ai-runs/{runId}/cancel` takes the same inputs and returns 200 on cancellation, or 409 if the answer already committed.
* `POST /conversations/{id}/handover` requires an ATTENDEE owner, `Idempotency-Key`, and exactly `{eventId,topic,summary,shareSummary:true}`. Summary must be 1–2000 characters and topic one of `TICKET_INFO`, `EVENT_PROGRAM`, `REFUND_SUPPORT`, `OTHER`. It returns 201 on creation or 200 on replay with `{operationId,sourceConversationId,targetConversationId,targetMessageId,messageSent,status,version,errorCode}`. Reuse with a different request returns 409 `IDEMPOTENCY_CONFLICT`. An ineligible event returns 409 `HANDOVER_UNAVAILABLE`; the human daily limit returns 429 `PRE_SALE_DAILY_LIMIT`. A partial result has `status:CONVERSATION_CREATED`, `messageSent:false` and a target ID; retry the same request and key to resume delivery.
* `GET /conversations/{id}/handovers/{operationId}` returns the owner’s current handover projection without sending a message.
* Socket `ai:status` sends `{conversationId,turnId,runId,attempt,status,deliveryStatus,version,updatedAt,errorCode?,retryable?}` only to the current owner participant. `errorCode` and `retryable` are omitted, never `null`, while the run has no error, and are always present for FAILED, CANCELLED and EXPIRED; every emitter uses one builder validated against [ai-status.schema.json](../ai-service/contracts/ai-status.schema.json). Events may arrive out of order; merge by identity/version and recover via history and detail. A successful status alone does not create an assistant message; `message:new` carries the committed message in its existing wrapper. Both events are emitted after commit.
* AI socket `message:redacted` sends only `{conversationId,messageId,contentStatus:"REDACTED"}` to current participants; clients clear displayed and cached content. It contains no answer or preview.

On reconnect or foreground, `sinceSeq` alone cannot detect redaction of older messages. Revalidate displayed and cached AI messages against fresh history pages before reuse; while revalidation is pending or offline, do not reuse unverified content. For the same message ID, REDACTED wins over a late AVAILABLE response: clear body, payload, preview and snippet, and discard stale responses. If conversation access is lost, clear its content and metadata. No unredaction mechanism is specified.

Operations requiring an idempotency key use 1–64 characters from `[A-Za-z0-9._:-]`, scoped to actor and operation, with replay retained at least seven days; the same key with a different normalized body returns 409 after a current permission check. Unknown input fields are rejected. Message `clientMessageId` is unique per sender: reuse in another conversation or with a different body returns 409. Send checks replay first, then archived state, active turn and quota before persistence. A replay returns the same message and current run projection.

Errors use the envelope above: 401 authentication, 403 `AI_FEATURE_FORBIDDEN`, 404 resource unavailable, 409 `IDEMPOTENCY_CONFLICT`, `CONVERSATION_ARCHIVED`, `AI_TURN_IN_PROGRESS`, `VERSION_CONFLICT`, `AI_RETRY_NOT_ALLOWED` or `AI_RESULT_ALREADY_COMMITTED`; 422 `AI_INPUT_INVALID`; 429 `AI_QUOTA_EXCEEDED` with `Retry-After` in seconds; and 503 `AI_DISABLED` when unavailable or disabled. Keep the draft on 409, 422, 429 and network errors. Provider failures after acceptance appear on the run, not as a failure of the original send.

### Internal service endpoints (not public)

These routes are service-to-service only, under `/internal/v1/`, and are never exposed through the public Gateway. Chat calls AI `POST /internal/v1/quota-checks` before send/retry, `POST /internal/v1/runs`, `GET /internal/v1/runs/{id}`, `POST /internal/v1/runs/{id}/cancel` and `POST /internal/v1/runs/{id}/ack`. AI calls Chat `POST /internal/v1/ai-context`, `/internal/v1/ai-progress` and `/internal/v1/ai-results`. See the [internal OpenAPI](../ai-service/contracts/ai-internal-p0.openapi.json). New calls use short-lived Auth service JWTs; context requires `ai:context:read`. Chat checks current account/session access with Auth before supplying context or committing results and fails closed. PUBLIC_RAG `accessVersion` is opaque, generated by Chat as `public_rag:` plus the check's `checkedAt`. Dispatch retries use the identical body and key `chat-run:{runId}`. ACK is `COMMITTED` or `SUPPRESSED` only.

### Feature configuration

`AI_CHAT_ENABLED` defaults to false in Chat and AI; Gateway's `ROUTE_AI_SERVICE_ENABLED` also defaults to false. Chat uses `AI_INTERNAL_URL`, `AUTH_INTERNAL_URL`, `AUTH_ACCESS_AUDIENCE` and `AUTH_ACCESS_SCOPE` for service-to-service access. Disabling AI leaves authorized history readable and does not disable human chat. Browsers call the Gateway cross-origin, so the Gateway exposes `Retry-After`, `Location` and the correlation header via CORS; set `GATEWAY_CORS_ALLOWED_ORIGINS` to the real frontend origin(s) in every deployed environment, otherwise the quota countdown and retry Location are invisible to the app. No credentials belong in examples.

## Conversations

| Method | Path | Request | Response |
| --- | --- | --- | --- |
| POST | `/conversations` | `contextType`, `contextId`, optional `initialMessage`; Event also requires `topic` | `{ id, message?, warningCode? }`; `201` for a new conversation, `200` for an existing conversation |
| GET | `/conversations` | Optional `filter`, `limit`, `cursor` | `{ conversations, hasMore, nextCursor }` |
| GET | `/conversations/{id}` | — | `{ conversation, participants }` |
| GET | `/conversations/{id}/messages` | Optional `limit`, `beforeSeq` or `sinceSeq` | `{ messages, hasMore, nextBeforeSeq }` or `{ messages, hasMore, nextSinceSeq }` |
| POST | `/conversations/{id}/messages` | Message object | `{ message, warningCode? }`; `201` if created, `200` on idempotent replay |
| POST | `/conversations/{id}/read` | `{ "seq": 0 }` | `{ lastReadSeq }` |
| PATCH | `/conversations/{id}/participants/me` | `{ "pinned": true, "muted": false }`; at least one field | `{ pinned_at, muted }` |
| PATCH | `/conversations/{id}/handling-status` | `{ "handlingStatus": "OPEN" \| "ANSWERED" \| "RESOLVED" }` | `{ handlingStatus }`; Event organizer only |
| GET | `/unread-count` | — | `{ unreadCount }`, counting unread messages across active conversations |

Each item in `conversations` includes `vendor_id`, `organizer_id`, and `participants`, an array of active participants including the caller. Each participant has `user_id`, `role`, `display_name`, `avatar_url`, `participant_badge`, and `registration_code`. Fields without a value are `null`. Participant names and avatars are stored snapshots; the current service can use fallback names and does not synchronize profile changes. The caller's `last_read_seq`, `pinned_at`, `muted`, and `unread_count` remain specific to the caller. Only active participants can retrieve a conversation's data.

### Create a conversation

For a service or booking, `contextType` is `SERVICE` or `BOOKING` and `contextId` is the corresponding Marketplace identifier. Marketplace verifies the participants. The organizer starts a service inquiry; either verified booking participant may open a booking conversation.

```json
{
  "contextType": "SERVICE",
  "contextId": "service-id",
  "initialMessage": {
    "clientMessageId": "unique-client-id",
    "kind": "TEXT",
    "body": "Please tell me about this service."
  }
}
```

For an Event, `contextType` is `EVENT`, `contextId` is an Event UUID, and `topic` is one of `TICKET_INFO`, `EVENT_PROGRAM`, `REFUND_SUPPORT`, or `OTHER`. An Attendee opens the conversation with the Event organizer. Event must be approved and published for a new conversation. The service checks Order to assign `PRE_SALE` or `TICKET_HOLDER`.

```json
{
  "contextType": "EVENT",
  "contextId": "00000000-0000-0000-0000-000000000001",
  "topic": "TICKET_INFO"
}
```

For `PRE_SALE`, at most three Attendee messages may remain unanswered in the conversation. When opening without a confirmed ticket, the limit is five Event conversations created by that Attendee during the Vietnam calendar day; the count includes conversations created with a confirmed ticket. Reopening an existing conversation does not create another. An Event organizer can reply only after the Attendee has sent a message; after reopening, the Attendee must send a new message first. A `registration.confirmed` event can upgrade an existing `PRE_SALE` participant after Order confirms the registration.

An optional initial message and the new conversation are saved in one transaction. A message requires nonblank `clientMessageId` (at most 64 characters), `kind: "TEXT"`, and a nonblank `body` (at most 50,000 characters). `clientMessageId` is unique per sender; reusing it in another conversation returns `409 IDEMPOTENCY_CONFLICT`.

### Reading and pagination

`filter` is `all`, `unread`, `pinned`, `open`, `ticket_holder`, or `pre_sale`. The last three select Event conversations where the caller is the organizer; `open` matches `handling_status=OPEN`. List cursors are opaque: pass `nextCursor` back unchanged. Limits default to 50 and have a maximum of 100.

Messages are returned newest first when `sinceSeq` is absent. Use a positive `beforeSeq` for older messages. For synchronization after reconnect, use `sinceSeq` (zero is allowed): results are oldest first. The two parameters cannot be combined. When `hasMore` is true, continue with the corresponding `nextBeforeSeq` or `nextSinceSeq`.

The read `seq` is a nonnegative safe integer no greater than the conversation's latest sequence. Read progress never moves backwards. Message responses and conversation previews do not expose `original_body`.

### Filtering and archived conversations

Contact information is filtered for service and Event messages, and for booking messages unless Marketplace verifies both a confirmed booking and a verified deposit. If booking verification is unavailable, sending remains filtered. A newly masked message returns `warningCode: "CONTACT_INFO_MASKED"`. Previously masked messages remain masked even if contact access is later unlocked. A sender cannot edit or delete a message through this API.

`ARCHIVED` conversations can be read but reject new messages with `409 CONVERSATION_ARCHIVED`. An idempotent replay of a message already accepted can return the existing message. For Event, `POST /conversations` without an initial message can return the ID of an existing archived conversation even when the Event is no longer published.

## Vendor SLA and moderation

| Method | Path | Request | Response |
| --- | --- | --- | --- |
| GET | `/vendors/{vendorId}/sla-metrics` | Any authenticated caller | `{ vendorId, vendorResponseRate, vendorAvgResponseMinutes }` |
| POST | `/admin/conversations/{id}/sla/cancel-spam` | Admin JWT | `{ conversationId, status: "CANCELLED_SPAM", changed }` |
| POST | `/admin/messages/{id}/redact` | Admin JWT; `{ "reason": "at least 10 characters" }` | `{ messageId, body }` |

The default for a vendor without metrics is response rate `100` and average `null`. SLA tracks the first organizer inquiry and the vendor's first response. Masked messages still count; an Admin can exclude confirmed spam. Metrics use completed valid inquiries in the last 30 days, adding older valid inquiries if needed to reach 10. A redaction retains the original text for audit, replaces the visible body, writes an audit entry and emits `message:redacted`. Repeating it returns `409 MESSAGE_ALREADY_REDACTED`.

## Socket.IO

Use WebSocket transport and `path: "/api/v1/chat/socket"`. The preferred browser authentication is `auth: { token: accessToken }`; a bearer header or query token is also accepted. The JWT must have `typ: "access"`, a valid `exp`, and `userId`. Invalid handshakes return `AUTHENTICATION_FAILED`. When an open socket's token expires, the server emits `auth:error` with `{ code: "TOKEN_EXPIRED" }` and disconnects it; reconnect with a valid token.

| Direction | Event | Payload |
| --- | --- | --- |
| Server → client | `message:new` | `{ message }` |
| Server → client | `message:redacted` | `{ messageId, body }` |
| Server → client | `conversation:read` | `{ conversationId, userId, seq }` |
| Server → client | `conversation:updated` | `{ conversation }`, including `participants`, `vendor_id`, and `organizer_id`; read and preference fields are specific to the recipient |
| Server → client | `typing` | `{ conversationId, userId, isTyping }` |
| Server → client | `user:presence` | `{ userId, online, lastSeenAt }` |
| Server → client | `sync:required` | `{ conversationId }` |
| Client → server | `typing:start`, `typing:stop` | `{ conversationId }` |
| Client → server | `presence:ping` | `{}` |

Messages are sent through REST. Presence and typing are shared with participants of active conversations; presence snapshots are also sent on connection and refreshed periodically. Socket.IO uses Redis to distribute events across instances. On reconnect, use `sinceSeq` for each conversation to recover messages. Server-initiated `sync:required` is not a substitute for reconnect synchronization.

Browser origins must be included in `GATEWAY_CORS_ALLOWED_ORIGINS`. `CHAT_SOCKET_PROXY_ORIGINS` allows internal proxy origins; Compose uses `http://chat-service:8080`.

## Operational endpoints

The internal endpoints `/actuator/health/liveness` and `/actuator/health/readiness` do not require a JWT. `/api/v1/chat/health` and `/api/v1/chat/ready` require a bearer token. Readiness reports PostgreSQL, Redis and, after the Order event consumer is started, its Kafka consumer status. See [README.md](README.md) for configuration and deployment.

For AI_CHAT history, source references are rechecked on each read. Withdrawn or forbidden sources permanently redact the assistant message and clear its preview; unavailable checks withhold its body and payload for that response without persisting a redaction. The message keeps its id and seq and returns `contentStatus: "REDACTED"` with null body and payload. AI owner socket event `message:redacted` contains exactly `{conversationId, messageId, contentStatus: "REDACTED"}`; human-chat events are unchanged.

`POST /internal/v1/content-invalidations` accepts service JWT `sub=ai-service`, `aud=chat-service`, scope `chat:content-invalidate`. The Idempotency-Key equals the eventId. Body: `{schemaVersion:1,eventId,occurredAt,reason,refs:[{owner,resourceType,resourceId}]}`, with reason `WITHDRAWN`, `DELETED`, or `SCOPE_REVOKED`. It returns `{accepted:true,redactedCount}`; same-key replay returns the original response and a changed body returns 409 `IDEMPOTENCY_CONFLICT`.
