# Chat API

The public REST base path is `/api/v1/chat`. Unless stated otherwise, requests require `Authorization: Bearer <access-token>`. Conversation operations require an active participant; Admin operations require a JWT role of `ADMIN` or `ROLE_ADMIN`. The Socket.IO path is `/api/v1/chat/socket`.

Conversation, participant and message database fields use snake_case. PostgreSQL `BIGINT` values such as `seq` and `last_read_seq` are returned as decimal strings. API wrapper fields such as `warningCode` use camelCase. Errors have the shape `{ "code": "...", "message": "...", "correlationId": "...", "details": [] }`.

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
