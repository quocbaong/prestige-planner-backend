# Thiết kế contract, dữ liệu và tích hợp AI — Prestige Planner

> **Quyết định P0, 11/11/2026:** Provider inference là DeepSeek, model cấu hình ban đầu `deepseek-flash`; embedding chưa chốt. Khả năng truy cập API, benchmark tiếng Việt, tool calling, JSON, latency và usage accounting đều NOT_VERIFIED; chưa đánh dấu production-ready. Local không áp trần tổng chi phí phát triển/test, nhưng vẫn xây usage/cost tracking và budget cấu hình được, cùng timeout, token/retry limits và concurrency. Sử dụng cùng logic cho local và production. Quyết định này thay các mô tả trước đó coi provider/model hoàn toàn chưa chọn.


Phiên bản thiết kế 1.1, 10/11/2026. Đọc cùng [plan](AI_SERVICE_FE_IMPLEMENTATION_PLAN.md) và [nghiệp vụ](AI_SERVICE_BUSINESS_SPEC.md). Đây là contract đích dạng thiết kế; endpoint gắn NEW/GAP chưa tồn tại. OpenAPI/AsyncAPI machine-readable là deliverable bắt buộc P0/P1 trước implementation endpoint tương ứng, không được tuyên bố đã có chỉ vì tài liệu này mô tả schema.

## 1. Quy ước chung

- Public đi qua Gateway, access JWT; internal service authentication riêng và không route public. `X-Correlation-ID` được kiểm tra độ dài, server sinh nếu thiếu; phản hồi echo correlationId an toàn.
- Resource mới dùng UUID; reference từ service khác giữ opaque string, không ép đổi ID owner. Thời gian RFC3339 UTC (`...Z`), hiển thị timezone Event/user. Money decimal string + currency ISO code, không float.
- AI API mới camelCase; Chat DB/message snake_case giữ contract hiện có. Chat `seq` là decimal string ở response/socket; FE không biến thành Number nếu có nguy cơ vượt safe integer. Read request theo giới hạn hiện có đến khi contract read-seq mở rộng. Conversation.version và run.version là hai sequence độc lập; không dùng lẫn khi gửi expectedVersion.
- `Idempotency-Key`: 1–64 ký tự `[A-Za-z0-9._:-]`, scope actor + operation + key, giữ replay tối thiểu 7 ngày. Cùng key/cùng normalized body → cùng resource; khác body → 409. Check quyền hiện tại trước trả replay; key không cấp lại quyền bị thu hồi.
- Mutating command mới yêu cầu key, trừ DELETE đã idempotent; optimistic version vẫn bắt buộc. Message dùng `clientMessageId` theo contract Chat; AI_CHAT nâng rule khác body cùng ID → conflict, không đổi human chat im lặng.
- API AI JSON body giới hạn 1 MiB; field limits nhỏ hơn theo business spec. Object v1 reject unknown input fields; caller không gửi requester/role/budget/model/promptVersion nếu không nằm trong schema. GET list dùng `limit` 1–50 mặc định 20, opaque cursor, `{items, nextCursor, hasMore}`; Chat giữ default/max và wrapper riêng hiện có.
- Mọi async create job trả 202 + Location trỏ endpoint GET thuộc public resource; tạo document draft/conversation trả 201; replay create trả 200. Các HTTP statuses này không biểu thị model đã tạo câu trả lời.
- Version integer bắt đầu 1, tăng khi thay state; mutation nguồn/activation dùng `expectedVersion`; mismatch 409 `VERSION_CONFLICT`. expectedVersion không thay idempotency key.
- Error envelope: `{code:string,message:string,correlationId:string,details:[{field:string,reason:string}]}`; không lộ stack/provider key/raw owner response.

## 2. Schemas dùng chung

| Schema | Required fields / constraints | Optional / lưu ý |
|---|---|---|
| CapabilityResponse | `schemaVersion=1`, `features` map feature → `{enabled,reasonCode}`, `limits` | Feature keys aiChat/rag/personalTools/copilot/knowledge/recommendations/sentiment/forecasting/pricing/handover/aiAssistedReply; enabled false khi dependency fail; không coi đây là authorization |
| RunProjection | `id`, `turnId`, `attempt` >=1, `status`, `deliveryStatus`, `version`, `createdAt`, `updatedAt` | `errorCode`, `retryable`, `messageId`, `deadlineAt`; không có raw trace |
| Page | `items[]`, `hasMore:boolean`, `nextCursor:string|null` | Cursor bind scope/filter, không tái dùng tenant khác |
| Citation | `id`, `documentId`, `documentVersion`, `chunkId`, `title`, `sourceType` | `excerpt` <=500 chars nếu còn quyền; `availability=AVAILABLE|WITHDRAWN|FORBIDDEN`; frontend lấy excerpt qua source read khi cần |
| ResourceCard | `type=EVENT|ORDER|TICKET`, `resourceId`, `title`, `status`, `asOf`, `routeKey`, `routeParams` | title <=255; routeKey do server map, không arbitrary URL; không QR/code/payment link |
| AIAnswerPayload | `schemaVersion=1`, `turnId`, `runId`, `outcome`, `citations[]`, `cards[]` | body nằm ở Chat message.body; outcome ANSWERED/NEEDS_CLARIFICATION/INSUFFICIENT_EVIDENCE/BLOCKED; tối đa 6 citations, 10 cards |
| Generation | `id`, `type`, `status`, `version`, `createdAt`, `expiresAt` | `artifact`, `missingFields[]`, `assumptions[]`, `warnings[]`, `sourceRevision`, `errorCode`; chỉ artifact SUCCEEDED hợp lệ để preview |
| ReportJob | `id`, `type`, `eventId`, `status`, `version`, `createdAt` | `result`, `sourceWatermark`, `dataStatus=READY|NO_DATA|LOW_SAMPLE|INSUFFICIENT_DATA|STALE|DATA_QUALITY_BLOCKED|POLICY_REQUIRED` |
| Usage | `periodStart`, `periodEnd`, `resetAt`, `currency=USD`, `estimatedCost`, `settledCost`, `unreportedCalls`, `requestCount`, `inputTokens`, `outputTokens`, `remainingRuns` | tokens integer >=0, cost decimal; unknown usage không điền 0 như đã settle |

Run states và delivery states theo §8. Trạng thái semantic NO_DATA không nhất thiết là job FAILED: job SUCCEEDED + dataStatus=NO_DATA là kết quả hợp lệ.

## 3. Public AI Chat — Chat Service

Base `/api/v1/chat`. Tất cả NEW, trừ endpoint history/messages/list hiện có được mở rộng theo type.

| Endpoint | Input | Output / quyền / side effect |
|---|---|---|
| `POST /ai/conversations` | key; `{context?:{type:"EVENT",eventId},locale?:"vi-VN"|"en-US"}` | 201 `{id,type:"AI_CHAT",context,locale,aiLifecycle:"OPEN",version:1,createdAt}`; key replay 200; không tự tìm conversation cũ khác key |
| `GET /conversations?type=AI_CHAT` | filter/limit/cursor theo Chat | `{conversations,hasMore,nextCursor}`; chỉ participant hiện tại; default type HUMAN_CHAT trong giai đoạn compatibility, FE chủ động query type |
| `GET /conversations/{id}` | existing | `{conversation,participants,activeAiRun?:RunProjection}`; AI virtual actor không là participant được đăng nhập |
| `GET /conversations/{id}/messages` | existing beforeSeq/sinceSeq, loại trừ nhau | Existing `{messages,hasMore,nextBeforeSeq|nextSinceSeq}`; assistant payload filter ACL hiện tại trước return |
| `POST /conversations/{id}/messages` | `{clientMessageId,kind:"TEXT",body}`; body 1–4000 chars cho AI | Existing 201/200 `{message,aiRun,correlationId}`; user role từ auth; body không có sender_role/payload |
| `POST /ai/conversations/{id}/archive` | key; `{expectedVersion}` | 200 conversation; 409 nếu turn active; owner participant only |
| `GET /conversations/{id}/ai-runs/{runId}` | run path phải thuộc conversation | 200 RunProjection; 404 khi không thuộc hoặc không có quyền |
| `POST /conversations/{id}/ai-runs/{runId}/retry` | key; `{expectedVersion}` | 202 RunProjection attempt mới; FAILED/EXPIRED retryable only, không regenerate answer SUCCEEDED |
| `POST /conversations/{id}/ai-runs/{runId}/cancel` | key; `{expectedVersion}` | 200 RunProjection CANCELLED nếu CAS thắng; 409 nếu đã commit answer; replay trả trạng thái hiện tại |
| `POST /conversations/{id}/handover` | key; `{eventId,topic,summary,shareSummary:true}` | 200/201 `{operationId,targetConversationId,messageSent,targetMessageId,status}`; summary 1–2000 chars đã preview; topic enum human hiện có |
| `GET /conversations/{id}/handovers/{operationId}` | owner participant | Handover projection; không re-send khi polling |

`shareSummary=false` hoặc thiếu field → 422, không gửi. Handover chỉ cho AI_CHAT; target do Chat owner xác minh theo rule human. Status `PENDING|CONVERSATION_CREATED|DELIVERED|FAILED`; response partial có target ID nếu đã tạo. Operation ID bền vững để tiếp tục/reconcile.

**Ví dụ AI_CHAT request hợp lệ** (IDs dạng UUID minh họa trong body có scope là định danh mẫu, không dữ liệu thật):

```json
{
  "clientMessageId": "9e6d5804-7c2b-44b2-af36-b2c148ad6bf6",
  "kind": "TEXT",
  "body": "Sự kiện này có cho đổi vé không?"
}
```

**Ví dụ send response:**

```json
{
  "message": {
    "id": "d2f2be2f-5942-41d4-a64d-ec787f8b33a3",
    "conversation_id": "cae3638c-ac8b-40df-9a64-f51d6ef81303",
    "seq": "1",
    "sender_id": "caller-reference",
    "sender_role": "ATTENDEE",
    "client_message_id": "9e6d5804-7c2b-44b2-af36-b2c148ad6bf6",
    "kind": "TEXT",
    "body": "Sự kiện này có cho đổi vé không?",
    "payload": null,
    "moderation_status": "CLEAN",
    "created_at": "2026-11-10T10:00:00Z"
  },
  "aiRun": {
    "id": "7c2c59d7-77b6-47f8-b537-8930bbd4ba27",
    "turnId": "0d7fb654-a630-41b9-a2b9-6744b07d8df5",
    "attempt": 1,
    "status": "QUEUED",
    "deliveryStatus": "PENDING",
    "version": 1,
    "createdAt": "2026-11-10T10:00:00Z",
    "updatedAt": "2026-11-10T10:00:00Z",
    "deadlineAt": "2026-11-10T10:01:30Z"
  },
  "correlationId": "ai-example-01"
}
```

## 4. Public capabilities, source read, feedback và usage — AI Service

| Endpoint | Input | Success / authorization |
|---|---|---|
| `GET /api/v1/ai/capabilities` | Auth | 200 CapabilityResponse; policy check theo caller |
| `GET /api/v1/ai/citations/{citationId}` | Auth + run/conversation reference đã bind server | 200 Citation + safe content snippet; quyền nguồn + Chat participant hiện tại; 404 hoặc 410 nếu withdrawn phù hợp anti-enumeration |
| `POST /api/v1/ai/feedback` | `{runId,rating:"HELPFUL"|"NOT_HELPFUL",reasonCode?,comment?}`; key | 201/200 `{id,runId,rating,updatedAt}`; comment <=1000, redact; requester only; upsert trên user/run |
| `GET /api/v1/ai/usage/me` | `period=DAY|MONTH` mặc định DAY | 200 Usage; không arbitrary userId |
| `GET /api/v1/ai/admin/usage` | Admin permission; from/to tối đa 31 ngày, feature/provider optional, cursor | 200 Page aggregates; không raw prompts; organization filter chỉ khi policy cho phép |

Không có endpoint tùy ý “chạy prompt với model X” cho client. User prompt version/provider luôn do feature config quyết định.

## 5. Public knowledge workflow — AI Service

Document là identity ổn định, versions bất biến sau submit; `version` concurrency riêng của aggregate, `documentVersion` là content revision. Không gộp hai field.

| Endpoint `/api/v1/ai/knowledge` | Input / validation | Success / quyền |
|---|---|---|
| `POST /documents` | key; `{title,sourceType,scope,eventId?,text,locale,effectiveFrom?,effectiveTo?}` | 201 DocumentDetail DRAFT version 1; title 1–255, text 1–100000 chars; eventId required cho EVENT scopes, forbidden PLATFORM |
| `GET /documents` | scope/eventId/status, Page | 200 Page DocumentSummary; quyền filter tại query |
| `GET /documents/{id}` | owner/moderator; documentVersion optional | 200 DocumentDetail; text không lộ cho user chỉ xem citation |
| `POST /documents/{id}/versions` | key; `{expectedVersion,title,text,locale,effectiveFrom?,effectiveTo?}` | 201 version draft mới; không sửa immutable version; scope/eventId thay thì tạo document riêng |
| `POST /documents/{id}/versions/{n}/submit` | key; `{expectedVersion}` | 200 PENDING_REVIEW public scope; EVENT_OWNER_ONLY chuyển APPROVED theo audited exemption; freeze text |
| `POST /documents/{id}/versions/{n}/review` | key; `{expectedVersion,decision:"APPROVE"|"REJECT",reason}` | 200 APPROVED/REJECTED; Admin moderation; reason 10–1000; creator rule theo policy |
| `POST /documents/{id}/versions/{n}/activate` | key; `{expectedVersion}` | 200 active revision khi approved + READY + effective; owner-only scope có review exemption ghi audit |
| `POST /documents/{id}/reindex` | key; `{documentVersion,expectedVersion}` | 202 `{jobId,documentId,documentVersion,status}`; không active version mới tự động |
| `GET /jobs/{id}` | đúng source scope | 200 `{id,documentId,documentVersion,status,version,createdAt,updatedAt,errorCode?}` |
| `DELETE /documents/{id}` | `expectedVersion` query | 204 sau revoke transaction; purge async; replay deleted scope được trả 204 nếu caller vẫn được biết resource |
| `POST /documents/{id}/versions/{n}/withdraw` | key; `{expectedVersion,reason}` | 200 WITHDRAWN; chặn retrieval/delivery ngay, worker purge async |

DocumentDetail fields: id,title,sourceType,scope,eventId|null,ownerRef,documentVersion,version,approvalStatus,indexStatus,isActive,effectiveFrom/To|null,locale,checksum,text,createdAt,updatedAt,reviewReason|null. Summary bỏ text/checksum chi tiết nếu không cần. Reindex job không tự approve. Sau review APPROVE có thể enqueue ingestion bằng outbox trong transaction; operator/UI vẫn phải activate khi job READY, không double enqueue nếu reindex được nhấn lại cùng key.

Scope `EVENT_OWNER_ONLY` submit do owner, server auto-approve theo exemption đã kiểm quyền; không gọi moderator review endpoint để tự cấp quyền public. Rule exemption và approval action được ghi rõ trong audit event. Activation vẫn yêu cầu READY và hiệu lực hợp lệ.

## 6. Public Organizer generations — AI Service

| Endpoint | Input | Success |
|---|---|---|
| `POST /api/v1/ai/organizer/generations` | key; `{type,brief,locale,timezone,eventId?,constraints?,formRevision?}` | 202 Generation, ORGANIZER; brief 1–8000 chars; constraints schema allowlist |
| `GET /api/v1/ai/organizer/generations/quota` | ORGANIZER; không body | 200 `{day,resetAt,text:{used,limit,remaining},banner:{used,limit,remaining}}`, `Cache-Control: private, no-store`; đếm theo requester trong ngày giờ Việt Nam đúng như bộ trừ lượt (banner chỉ tính `CHARGED`, limit banner đọc từ cài đặt Admin); 503 `AI_DISABLED` khi tắt Copilot |
| `GET /api/v1/ai/organizer/generations/{id}` | requester + current owner check nếu có eventId | 200 Generation, không trả expired/private result khi mất quyền |
| `POST /api/v1/ai/organizer/generations/{id}/cancel` | key; `{expectedVersion}` | 200 Generation; CAS, terminal success không bị cancel giả |
| `POST /api/v1/ai/organizer/generations/{id}/retry` | key; `{expectedVersion}` | 202 Generation ID mới `retryOf`; chỉ lỗi retryable, giữ brief/context references hợp lệ |

type enum EVENT_DRAFT/DESCRIPTION/SCHEDULE/TIMELINE/CHECKLIST/BANNER/MARKETING_EMAIL/MARKETING_SOCIAL/ANNOUNCEMENT. Constraints chỉ gồm audience,maxAttendees,startDate,endDate,venue,address,city,eventFormat,tone,maxItems,existingContent theo schema từng type; dữ liệu chưa có trong owner contract chỉ là brief, không âm thầm gửi owner API như field có thật.

| Artifact type | Required output schema |
|---|---|
| EVENT_DRAFT | `{title,description,shortDesc,category?,tags[],venue?,address?,city?,startDate?,endDate?,timezone}`; thiếu thông tin → null + missingFields, không fabricate |
| DESCRIPTION | `{description,shortDesc}` |
| SCHEDULE | `{items:[{clientItemId,title,description?,speaker?,location?,startTime,endTime,sortOrder}]}`; tối đa 30 items |
| TIMELINE | `{items:[{clientItemId,title,description?,startTime,endTime?,resourceRef?}]}`; lưu qua `POST /timelines`: `dueDate = endTime ?? startTime`, status `PENDING`, progress 0 (chốt 2026-11-29) |
| CHECKLIST | `{items:[{clientItemId,title,dueAt?,assigneeSuggestion?,category}]}`; không tự tạo task giao người; lưu qua `POST /checklist-items`: `dueDate = dueAt`, `note = category`, `assigneeSuggestion` chỉ hiện ở preview, không lưu (chốt 2026-11-29) |
| BANNER | `{images:[{imageId,url,expiresAt,width,height,mimeType}],aiGenerated:true,provider:"cloudflare"|"openai"}`; tối đa 4 ảnh, ít hơn kèm warning `SAFETY_FILTERED`; `url` chỉ requester đọc, hết hạn cùng artifact (24h). Với `openai`: ảnh 1–2 là poster có chữ do model vẽ theo mức ảnh mẫu (nhãn, tiêu đề, câu phụ, đối tượng, ngày, giờ, địa điểm, địa chỉ, tối đa 4 nội dung chính — prompt BANNER v4 trích từ brief; trường nào chứa số không có trong brief thì bỏ, tiêu đề chứa số lạ thì bỏ cả poster; không diễn giả/QR/logo/lịch trình dài), ảnh 3–4 là tranh hoàn chỉnh không chữ; cả 4 ảnh không có người, phong cách tự nhiên, luôn theo "Yêu cầu hình ảnh" của organizer. Ảnh `cloudflare` (dự phòng) đều không chữ vì model vẽ chữ méo (quyết định 2026-12-02); Web không ghép chữ, upload nguyên ảnh đã chọn qua API banner của Event Service khi lưu (Business Spec §9.1, quyết định 2026-11-30). Quota riêng theo setting `banner.dailyGenerationsPerOrganizer` (mặc định 5) generation BANNER/Organizer/ngày → 429 `AI_QUOTA_EXCEEDED` kèm reset time; hết neuron Cloudflare toàn hệ thống → 429 `AI_QUOTA_EXCEEDED` (scope hệ thống) kèm reset time, không trừ lượt Organizer. Admin settings (cùng pattern `/api/v1/admin/settings/{event,payment,security,branding,notification}`): `GET /api/v1/admin/settings/ai` → `[{settingKey,settingValue,valueType}]`; `POST /api/v1/admin/settings/ai` body `{settingKey:"banner.dailyGenerationsPerOrganizer",settingValue:"5",valueType:"integer"}` → 200; key lạ/giá trị ngoài 1–10 → 422 `AI_INPUT_INVALID`; không phải ADMIN → 403 `AI_FEATURE_FORBIDDEN`. Lưu ở bảng `ai_settings(setting_key PK, setting_value, value_type, updated_at, updated_by)` trong DB ai-service; gateway route `/api/v1/admin/settings/ai` → ai-service |
| MARKETING_EMAIL | `{subject,preheader?,bodyText}` |
| MARKETING_SOCIAL / ANNOUNCEMENT | `{headline?,bodyText}` |

`formRevision` echo khi response để FE phát hiện form đã sửa. `missingFields`/warnings/assumptions luôn ở envelope, không render như content đã xác minh. Output bị cắt/empty/invalid schema → repair có giới hạn hoặc AI_OUTPUT_INVALID, không trả status success với JSON lỗi. Apply form/save không thuộc AI endpoint; xem §10.

## 7. Contract features sau MVP — cần owner data gate trước mở

| Endpoint | Input | Output / policy |
|---|---|---|
| `GET /api/v1/ai/recommendations/events` | category?, city?, fromDate?, limit 1–10, cursor? | `{mode,items:[{eventId,score?,reasonCode,asOf}],hasMore,nextCursor,rankingVersion}`; server resolve consent; không nhận userId |
| `PUT /api/v1/users/me/ai-personalization-consent` (NEW ở User, đích đề xuất) | `{enabled,policyVersion,expectedVersion}` | consent record + changedAt; không lưu consent song song làm source of truth ở AI |
| `POST /api/v1/ai/organizer/reports` | key; `{type:"SENTIMENT"|"DEMAND_FORECAST",eventId,from?,to?,horizonDays?,ticketTypeIds?}` | 202 ReportJob; owner check, horizon 7/14/30 cho forecast, time range max theo source retention |
| `GET /api/v1/ai/organizer/reports/{id}` | current owner | ReportJob + result; source watermark đổi → dataStatus STALE |
| `GET /api/v1/ai/organizer/events/{eventId}/reports` | type?, Page | Page report summaries, không trigger generate khi GET |
| `POST /api/v1/ai/organizer/pricing-suggestions` | key; `{eventId,ticketTypeId,forecastReportId}` | 202 job reference; worker đọc giá/policy owner; client không tự đặt floor/ceiling |
| `GET /api/v1/ai/organizer/pricing-suggestions/{id}` | current owner | ReportJob + PricingSuggestion; POLICY_REQUIRED khi thiếu policy |

SentimentResult: `{eventId,from,to,totalReviews,excludedCount,unclassifiedCount,classifiedCount,counts:{positive,neutral,negative},ratios:{positive,neutral,negative},topics:[{code,count}],summary,examples:[{reviewId,redactedExcerpt}],asOf,taxonomyVersion}`. Ratios là số trong [0,1], FE nhân 100, rounding có thể làm tổng hiển thị lệch nhỏ phải thống nhất format; server không sửa count để làm đẹp tỷ lệ.

ForecastResult: `{eventId,asOf,horizonEnd,metricDefinitionVersion,method,sourceWatermark,items:[{ticketTypeId,predictedAdditionalUnits,predictedFinalSold,remainingCapacity,intervalLow:null|number,intervalHigh:null|number}],evaluation:{mae,wape:null|number},warnings[]}`; units dự báo number >=0, không dùng để trừ kho. PricingSuggestion: `{eventId,ticketTypeId,currentPrice,suggestedPrice,currency,minPrice,maxPrice,changePercent,policyVersion,ownerVersion,forecastReportId,asOf,validUntil,rationaleFacts[],warnings[]}`.

Recommendation consent/review export/sales snapshot/pricing update hiện chưa xác minh đủ contract; implementation những pha này bị chặn theo §10, không hạ yêu cầu quyền chỉ để gọi được API.

## 8. Identity, durable jobs và state machine

### 8.1 Identity và uniqueness

- `turnId`: ổn định theo user message; Chat tạo. Một turn có nhiều run khi retry.
- `runId`: một attempt user-visible, Chat tạo trước response; retry tạo runId mới, attempt tăng và `retryOfRunId`. Auto retry provider trong run dùng `executionAttempt`, không tăng user-visible attempt.
- Chat unique `(conversation_id,source_message_id)` cho turn, `(turn_id,attempt)` cho run projection; partial unique một active turn/conversation; `accepted_answer_turn_id UNIQUE` bảo đảm không có hai canonical assistant answer trong một turn.
- AI run ID dùng cùng Chat run ID và unique idempotency `(source_service,operation_key)`. Job lease token/fencing version tăng mỗi lần claim; worker cũ không được commit sau hết lease.
- Manual retry chỉ cho run FAILED/EXPIRED retryable, turn chưa có accepted answer và không có run active; CAS expectedVersion ngăn hai tab tạo attempt mới cùng lúc. CANCELLED không tự retry; có thể gửi message mới rõ ràng.

### 8.2 States và quyền quyết định

AI execution: QUEUED → RUNNING → SUCCEEDED/FAILED/CANCELLED/EXPIRED. Terminal immutable; trạng thái quyền bị thu hồi là FAILED + AI_CONTEXT_REVOKED. Provider completed nhưng invalid output là FAILED.

Chat projection: executionStatus độc lập với deliveryStatus `PENDING|COMMITTED|SUPPRESSED|FAILED`. Chat là nơi quyết định user-visible cancel vs answer commit:

- Cancel thắng CAS trước result commit: projection CANCELLED/SUPPRESSED; AI có thể đã SUCCEEDED nhưng late result bị reject/suppress, không đổi Chat thành success. Audit lưu cả hai trạng thái để reconcile, không ép AI execution chạy ngược state.
- Result commit thắng: Chat SUCCEEDED/COMMITTED và messageId; cancel trả 409 AI_RESULT_ALREADY_COMMITTED.
- Callback đến sau deadline chưa commit: EXPIRED/SUPPRESSED; không phát nội dung cũ. Run retry mới dùng current attempt, callback run cũ không thể chiếm turn.

### 8.3 Internal endpoints (NEW, không public)

| Caller → owner / endpoint | Payload / checks | Response |
|---|---|---|
| Chat → AI `POST /internal/v1/runs` | `{schemaVersion:1,runId,turnId,attempt,conversationId,sourceMessageId,requesterRef,organizationRef?,feature,contextRefs[],authorizationMode,authorizationRef,deadlineAt,promptConfigRef,correlationId,causationId}`; service JWT; no bearer/refresh token | 202 `{runId,status,version}`; 200 replay, 409 payload conflict |
| AI → Chat `POST /internal/v1/ai-context` | `{runId,sourceMessageId,maxMessages,maxInputTokens}` + Chat-audience execution grant hoặc server-channel authorization PUBLIC_RAG theo §15.2 | `{conversationId,contextRevision,messages:[{id,role,body}],contextRefs,accessVersion}`; at most 20 recent messages and token budget, exclude revoked source excerpts |
| AI → Chat `POST /internal/v1/ai-results` | key=result eventId; `{schemaVersion:1,eventId,runId,turnId,attempt,sourceMessageId,status,outcome?,answer?,citations?,cards?,contentAccessRefs?,errorCode?,completedAt,version,correlationId,causationId}`; trusted AI principal + run bind | 200 `{accepted,messageId?,deliveryStatus,reasonCode?}` after commit/suppression; duplicate same result → same ACK; different result same key →409 |
| Chat → AI `POST /internal/v1/runs/{id}/cancel` | key + current Chat version/reason, service JWT | 200 latest execution; Chat suppression remains authoritative |
| Chat → AI `GET /internal/v1/runs/{id}` | service auth scoped to Chat registered run | safe state/result-delivery metadata for reconciliation |
| Chat → AI `POST /internal/v1/runs/{id}/ack` | `{resultEventId,messageId?,deliveryStatus}`; key | purge body timer starts on COMMITTED/SUPPRESSED ACK |

Public runId lookup cannot be forwarded as unrestricted internal GET. contentAccessRefs là danh sách server-owned `{owner,resourceType,resourceId,revision,accessScope}` cho mọi dữ liệu đã dùng trong answer/card; Chat lưu cùng message để recheck/redact body/preview/search, không expose raw grant. AI không được bỏ reference của nguồn private. Callback authorization validates originating AI service, registered run, source message, attempt, bounded payload and current requester/source access. status FAILED has no answer/cards; status SUCCEEDED requires valid outcome/body/payload và contentAccessRefs (có thể rỗng nếu không dùng dữ liệu nguồn). ACK not received → AI retries durable outbox; no terminal body lost just because socket emit failed.

### 8.4 Async authorization design (owner dependency, not existing Auth API)

Đề xuất **Auth-issued execution grant**, ký asymmetric JWT khác access token người dùng:

1. Chat nhận access JWT hợp lệ, xác minh participant và tạo intent đã xác thực. Gọi Auth internal registration qua service credential + user token chỉ trong request memory; Auth lưu authorization intent record và trả authorizationRef opaque. Chat outbox chỉ lưu reference và ID.
2. AI worker xin grant tại execution bằng authorizationRef + run ID và service identity. Auth kiểm tra intent chưa hết hạn/cancel, tài khoản/session còn hiệu lực và context không mở rộng. Owner service vẫn quyết định ownership/membership tại tool request.
3. Grant claims gồm `iss`, `sub=requester`, `act=ai-service`, `aud=one owner service`, `typ=delegated_access`, `run_id`, `authorization_ref`, `scopes`, resource constraints, `iat`, `exp`, `jti`; TTL đề xuất 60 giây, không vượt run deadline. Không cấp grant đa audience/all scopes mặc định.
4. Owner đọc read API dành cho AI hoặc adapter support grant, kiểm tra signature/aud/typ/scope/resource/current ownership. Khi cần revoke tức thì, owner introspect authorizationRef/session hoặc query trusted access-decision, không chỉ dựa exp JWT. Việc này phải có contract/test, không coi access JWT cũ là đã đáp ứng.
5. Intent lưu identity/session reference, scope/context/version/expiry, không raw access/refresh token. Hủy run/account/session revoke vô hiệu ref. Không lưu grant JWT vào DB/outbox/Kafka/log; worker memory only. Cấp lại sau crash cần Auth revalidate, không tự ký grant từ dữ liệu FE.

Auth endpoint names đề xuất (schema tối thiểu §16): `POST /api/v1/internal/ai-authorizations`, `POST /api/v1/internal/ai-authorizations/{id}/grants`, `POST /api/v1/internal/ai-authorizations/{id}/revoke`, `POST /api/v1/internal/ai-authorizations/introspect`. Chưa có trong code được kiểm tra; cần team Auth review, JWKS/key rotation/claim mapping và integration test trước personal tools/private context. Không thêm các path này vào Gateway public.

Nếu Auth chưa có cơ chế này, MVP chỉ dùng public approved knowledge + Chat context access do Chat xác minh trong server channel. AI không được dùng metadata requesterRef như chứng cứ quyền đọc private business data. Không dùng X-Service-Token compatibility của Ticket như delegated authorization.

### 8.5 Job/outbox/reconciliation

- PostgreSQL queue dùng claim transaction `FOR UPDATE SKIP LOCKED`, lease 30s, heartbeat 10s, fencing token; deadline và cancellation kiểm tra giữa bước và trước persist. Không giữ DB transaction trong lúc gọi mạng/model.
- Chat outbox dispatch tối đa theo deadline run; expired job chuyển terminal, không gọi provider. AI result outbox retry backoff tối đa 7 ngày theo retention; sau run deadline Chat chỉ ACK SUPPRESSED/EXPIRED, không giao answer muộn.
- Sweep mỗi phút: queued/run lease quá hạn, Chat projection không nhận trạng thái, result chưa ACK, budget reservation chưa settle. DLQ metadata an toàn, replay operator có audit + idempotency.
- Kafka nếu dùng cho notification/analytics có envelope `{eventId,eventType,eventVersion,source,aggregateId,occurredAt,correlationId,causationId,payload}`; topic mới dự kiến `prestige-planner.ai.events.v1`, provision trước dùng, không giả định đã tồn tại. AI run/context dispatch v1 qua authenticated HTTP outbox, không broadcast prompt/private answer trong Kafka.
- AI user message không phát MessageReceived vào human notification/SLA flow như tin Attendee hỏi Organizer; assistant response chỉ thông báo owner conversation theo preference. Nếu consumer cần event, tạo schema/condition type riêng và contract test.

## 9. Error catalogue và frontend recovery

| HTTP / async code | Trigger | Retry / UX |
|---|---|---|
| 401 AUTHENTICATION_REQUIRED | JWT missing/expired | Shared refresh một lần; socket reconnect với token mới; không retry tạo mới bằng key mới |
| 403 AI_FEATURE_FORBIDDEN | Role/scope không có capability | Disable đúng chức năng; không fallback credential |
| 404 RESOURCE_NOT_FOUND | Resource không có hoặc caller không được biết | Thông báo chung, không enum tài nguyên |
| 409 IDEMPOTENCY_CONFLICT | Cùng key, khác payload | Không tự retry, giữ draft cho user xử lý |
| 409 AI_TURN_IN_PROGRESS | Conversation còn active turn | Lấy active projection/history; giữ draft |
| 409 VERSION_CONFLICT / AI_RESULT_ALREADY_COMMITTED | CAS thua hoặc action stale | Refresh resource, không overwrite |
| 409 CONVERSATION_ARCHIVED | Gửi mới vào archive | Chỉ đọc, cho tạo conversation mới |
| 422 AI_INPUT_INVALID | Field, locale, giới hạn, schema sai | Inline field errors, không gọi provider |
| 429 AI_QUOTA_EXCEEDED / AI_CONCURRENCY_LIMIT | Run/token/cost cap hoặc concurrency | Retry-After/resetAt, không vòng retry tự động vô hạn |
| 503 AI_DISABLED / AI_QUEUE_FULL | Feature off hoặc worker pool không nhận | Message chưa commit thì báo chưa gửi; đã commit thì run terminal error |
| Async AI_TIMEOUT | Deadline/timeout đã hết retry | FAILED/EXPIRED retryable, explicit retry chỉ khi còn quota |
| Async AI_PROVIDER_UNAVAILABLE | Provider 429/5xx tạm thời, retries exhausted | Hiển thị lỗi an toàn; retryable theo deadline và policy |
| Async AI_OUTPUT_INVALID | JSON/schema/citation sai sau repair | Không render output hỏng, cho retry giới hạn |
| Async AI_CONTEXT_REVOKED | Account/participant/source/grant mất quyền | Không retry trước khi quyền khôi phục; suppress result |
| Async AI_BUDGET_UNAVAILABLE | Chưa cấu hình budget, reserve fail hoặc không biết cost worst case | Fail closed cho inference, human chat tiếp tục |
| 410 AI_ARTIFACT_EXPIRED | Artifact/source được phép biết nhưng đã hết hiệu lực | Sinh lại theo current version; không apply stale |

Socket `ai:status`: `{conversationId,turnId,runId,attempt,status,deliveryStatus,version,updatedAt,errorCode?,retryable?}` chỉ tới owner participant hiện tại. `message:new` giữ wrapper existing. Có thể tới đảo thứ tự: FE merge version/ID, không tạo assistant bubble từ status SUCCEEDED khi chưa có message. Reconnect đồng bộ message mới bằng `sinceSeq` và activeAiRun; đồng thời revalidate các message đang hiển thị hoặc trong cache theo mục History redaction. Polling dừng terminal và Chat history quyết định answer đã commit.

## 10. Mapping API owner đã kiểm tra và gap bắt buộc

Các endpoint dưới đây được xác nhận ở controller trong worktree, **chưa chứng minh production enable hoặc quyền đủ cho AI**. Không thay endpoint thực bằng đường minh họa `/orders`/`getMyTickets` trong plan tổng.

| Logical feature | Code/API hiện có | Adapter / gap |
|---|---|---|
| searchEvents / getEventDetails | Event PublicEventController: `GET /api/v1/events`, `GET /api/v1/events/{id}`, schedules/timeline | Audit EventQueryService access policy/visibility trước index hoặc trả recommendation; chỉ whitelist public DTO |
| getMyOrders / getOrderDetails | Order RegistrationController: `GET /api/v1/attendee/registrations`, `GET /api/v1/attendee/registrations/{registrationId}` | Controller dùng Identity.user; cần grant-compatible minimal read projection, filter nested QR/paymentUrl/PII trước model |
| getMyTickets / getTicketDetails | TicketCheckInController chỉ có `POST /api/v1/tickets/check-in`; TicketInternalController có `GET /api/v1/internal/tickets?registrationId=...` dùng compatibility token | **GAP:** không dùng internal list token để truy cập tùy ý. Thêm owner-authorized minimal read API và caller ownership check ở Ticket; có thể bổ sung Order→Ticket ownership reference đã xác minh |
| create/update Event draft | OrganizerEventController `POST /api/v1/organizer/events`, `PUT /api/v1/organizer/events/{id}` | FE gọi owner sau confirmation; create idempotency và update expectedVersion chưa thể hiện ở controller, cần owner support hoặc reconciliation contract |
| save schedule | ScheduleController `POST /api/v1/organizer/events/{eventId}/schedules`, PUT/DELETE item | Cần item idempotency + mapping clientItemId/revision và báo partial save; không retry POST mù |
| publish/approval/sales | OrganizerEventController PATCH `/{id}/publish`, `/submit-approval`, `/toggle-sales` | Đã có nhưng không nằm trong AI write allowlist |
| review data | ReviewController `GET /api/v1/attendee/reviews/events?eventId=...` | Không dùng endpoint này như organizer export nếu chưa audit quyền/consent; NEW paged owner-scoped review export + delete/update watermark cần cho sentiment |
| forecast sales history | Order/Ticket report API tồn tại theo domain nhưng time series liên tục chưa được chứng minh | NEW daily snapshot/API export theo Event/ticketType + watermark; backfill chỉ từ nguồn lịch sử đáng tin, không giả dữ liệu |
| pricing apply | TicketTypeController có `PUT /api/v1/organizer/events/{eventId}/ticket-types/{id}` | Controller update tồn tại nhưng chưa chứng minh policy/version/cooldown/idempotency; NEW/EXTENDED price command minimal đúng owner; current price snapshot/currency/policy/expectedVersion; gate P9 |
| personalization consent | User preference/organization nằm trong plan tổng | NEW consent source-of-truth ở User nếu chưa có; AI derived cache invalidate theo event/version |
| handover | Chat `POST /api/v1/chat/conversations`, Event topic + existing messages | Extension handover operation dùng create/open/send domain functions, giữ human participant/quota rule |

Minimal read API đích đề xuất tại owner: `POST /api/v1/internal/ai-read/orders/search`, `/orders/{id}`, `/tickets/search`, `/tickets/{id}`, `/reviews/export`, `/sales-snapshots`. Dùng POST cho filter body, read-only không có mutation; `aud`/scope giới hạn owner tương ứng, no public Gateway route. Tên phải được owner chốt trong P0, không tự claim endpoint đã có.

**Whitelist đưa model:**

- Event: id,title,category,public description/schedule,city,venue,public start/end/timezone,public status; invitation/meeting/private access URLs bị loại.
- Order: id,orderNumber,eventId,eventTitle,status,createdAt,confirmedAt,cancelledAt,finalAmount,currency,quantity và ticket summary đã lọc; không attendeeEmail/name/notes/coupon/paymentUrl/QR.
- Ticket: id,eventId,registrationId,ticketTypeName,status,checkedInAt; không ticketCode/qrCodeToken/qrImageUrl/secret.
- Review export: reviewId,eventId,redactedComment,rating nếu policy cho phép,createdAt,moderationState,revision; không userId/name/email hoặc raw metadata.
- Snapshot: aggregate quantity/capacity/price/time; không attendee list hoặc giao dịch cá nhân không cần thiết.

Typed card deep-link map do FE/BE config thống nhất: EVENT_DETAILS → route Event hiện có, MY_TICKETS → ví vé hiện có + selected ID; ORDER_DETAILS chỉ bật sau xác minh route FE. Không dùng payment link hoặc check-in endpoint làm deep link AI.

Price apply contract đích đề xuất (NEW, cần Ticket owner chốt): `PATCH /api/v1/organizer/events/{eventId}/ticket-types/{id}/price`, Idempotency-Key và body `{suggestionId,newPrice,currency,expectedVersion,policyVersion,confirmed:true}`. Owner kiểm tra suggestion provenance/expiry hoặc đọc bằng internal authenticated contract, rồi tự enforce current policy; không tin confirmed=true như bằng chứng đủ quyền. Response `{ticketTypeId,previousPrice,currentPrice,currency,version,changedAt}`. Sale closed/policy violation → 409; invalid money →422; replay cùng key → kết quả cũ sau kiểm quyền. Nếu owner chọn mở rộng PUT hiện có thì phải ghi lại schema/semantics tương đương trước nối FE; không ship hai đường ghi có quy tắc khác nhau.

## 11. Data model, transaction và migration

| Owner / table | Trường chính | Constraint / lifecycle |
|---|---|---|
| Chat conversations extension | ai_owner_id,ai_lifecycle,ai_context,locale,version | type-specific constraints; organizer_id/pair_key human chỉ bắt buộc HUMAN_CHAT; không tạo Organizer giả |
| Chat ai_turns | id,conversation_id,source_message_id,current_run_id,accepted_message_id,status,version | unique source message, partial active/conversation; transaction cùng user message/outbox |
| Chat ai_run_projections | id,turn_id,attempt,execution_status,delivery_status,deadline_at,error,version | unique turn/attempt; run ID bind callback |
| Chat messages extension | accepted_answer_turn_id + sender_role AI_ASSISTANT + payload version | unique accepted_answer_turn_id; server-only insert; type-specific projections |
| Chat ai_handover_operations | key,source_conversation,target_conversation,target_message,state,version | unique caller/operation key; recovery partial send |
| AI ai_runs | id,turn/ref IDs,requesterRef,authRef,feature,status,versions,deadline,error,timestamps | no canonical messages/raw bearer; unique source operation |
| AI ai_jobs / ai_run_attempts | run_id,lease_owner,lease_until,fencing_token,next_attempt_at,executionAttempt | indexed runnable status, no network tx, terminal immutable |
| AI knowledge_documents/versions/chunks | owner/scope/event,checksum,approval,index state,active pointer,vector,embedding_version | unique doc/content revision + chunk index; metadata index for ACL query |
| AI ingestion_jobs | document_version,action,state,lease,error | dedup version+embedding+action key |
| AI ai_tool_calls | run,tool,argument/result hashes,status,latency,ownerDecisionRef | redacted metadata only, no raw QR/private response |
| AI ai_result_outbox | event_id,run,short-lived encrypted payload,status,ACK,purge_at | unique run result event; encryption key ngoài DB; purge sau ACK |
| AI ai_usage_events | provider request ref,executionAttempt,pricing_version,tokens,cost,state | dedup billable call record; unknown cost conservative reserve |
| AI ai_budget_reservations | requester/org/feature bucket,amount,state,expires_at,version | atomic bucket reserve across replicas; settle idempotent |
| AI generation_artifacts / reports | requester,event,source revision,type,encrypted minimal input/result,expires_at,state | encrypted transient brief/artifact cho async worker; không làm Chat history; sensitive access recheck |
| AI feedback / audit | requester/run rating,action,scope/version,correlation | unique user/run; audit không raw prompt |
| User consent (owner) | user/purpose,enabled,policyVersion,changedAt,version | source of truth consent; AI chỉ derived cache |
| Auth authorization intent (owner) | authRef,requester/sessionRef,scopes/resources,expiry,revokedAt | no raw bearer/refresh token; current decision |

Migrations Chat phải rà soát last_message_preview, unread, participant join, contact filter, SLA jobs, archive worker, search/list filters và Kafka consumers: AI_CHAT không có Organizer thật. Backfill type HUMAN_CHAT cho bản ghi cũ, không thay ID/pair_key human; add nullable fields trước, deploy type-aware code sau rồi thêm constraints. Rollback bằng tắt feature, không downgrade xóa messages. ai_db role không SELECT chat_db/order_db/ticket_db.

Chat context chỉ lấy runtime qua Chat API, không persist full prompt trong ai_jobs. Copilot không có canonical Chat source thì lưu encrypted brief/constraints tối thiểu và formRevision trong generation job/artifact để worker nhận lại sau restart; TTL 24h, purge sau expiry/cancel theo policy. Retry chỉ khi input còn retention và quyền còn hợp lệ; nếu input đã purge yêu cầu user gửi brief mới. Knowledge text là dữ liệu nguồn được phép lưu riêng, mã hóa theo sensitivity, không phải inference log.

ACL recheck khi đọc lịch sử/citation cần tránh chỉ lọc UI: nếu stored answer body chứa excerpt/private dữ liệu bị thu hồi, Chat đánh dấu `contentAccessRefs` và suppress/redact **cả body/card/preview/search snippet**, không chỉ xóa citation chip. Notify `message:redacted`/conversation update; giữ audit theo Chat policy. Background purge có bounded SLA nhưng mọi GET/delivery phải enforce ngay trong request.

## 12. Provider adapter, cost và cấu hình triển khai

Interface logic: `generate(messages,tools,outputSchema,deadline,budget,modelConfig)`, `embed(texts,embeddingConfig)`, `generateImages(prompt,count,aspectRatio,deadline,budget,imageModelConfig)` và normalized usage/error. Image provider (cập nhật 2026-12-02): hai adapter — `openai` mặc định (`POST https://api.openai.com/v1/images/generations`, model `AI_IMAGE_OPENAI_MODEL` mặc định `gpt-image-2`, `size:"1536x864"` (16:9 gốc, không cắt), `quality:"low"` cố định, 1 ảnh/lời gọi → 4 lời gọi song song, ảnh ở `data[0].b64_json`, `moderation_blocked` = bị lọc; key `OPENAI_API_KEY` chỉ ở env; đo thật 02/12: 120 token ảnh ≈ 0,0036 USD/ảnh, pricing để 0,005 USD/ảnh cho dư) và `cloudflare` dự phòng (Workers AI `@cf/black-forest-labs/flux-2-klein-4b`, 1280×720, usage = neuron). Công tắc `AI_IMAGE_OPENAI_ENABLED` (compose mặc định true): true và có key → thử OpenAI trước, lỗi tạm thời (5xx/408/429/timeout, `insufficient_quota`, `billing_hard_limit_reached`) hoặc hết `AI_DAILY_COST_LIMIT` → chạy lại cả generation bằng Cloudflare; 401/403/ảnh sai kích thước → lỗi, không chuyển (lỗi cấu hình phải lộ ra); false hoặc thiếu key → chỉ Cloudflare. Adapter ảnh Google (Gemini image) đã gỡ 2026-12-02. Mỗi generation chỉ một provider; usage tính theo số ảnh trả về, giá trong pricing config theo provider. Chỉ implement một provider inference ở MVP; embedding adapter có thể khác. Không giả định OpenAI-compatible đồng nghĩa mọi parameter/strict-schema/streaming semantics giống nhau.

## Organizer free-text generation schema update (2026-12-02)

`EVENT_DRAFT.artifact` adds `registrationDeadline: Timestamp | null`. It is grounded only from an
explicit registration deadline in the brief, and must be no later than `startDate`; otherwise it
is null. This optional field is never included in `missingFields`.

`SCHEDULE.artifact.items[]` now requires `startClock` and `endClock` as local `HH:MM` strings.
`startTime` and `endTime` are nullable timestamps and are populated only when the event date is
grounded. Every item is checked against the grounded event window or the brief's clock range.
When the brief supplies no hours, the service proposes an agenda window and reports one assumption.
The service drops invalid items and never emits item paths in `missingFields`.
Each item also carries `dayOffset` (integer 0–29, default 0): the event day its clocks belong to,
0 being the first day. With a grounded start the service anchors `startTime`/`endTime` on
start day + `dayOffset`; items that land after the event end are dropped like any other
out-of-window item. Single-day events use 0 for every item.

Every generation envelope now includes `suggestions: string[]` (maximum five, deduplicated per
part). `missingFields` contains only these codes: `title`, `description`, `category`,
`eventFormat`, `venue`, `address`, `city`, `startDate`, `endDate`,
`maxAttendees`. Suggestions hold short prose for useful optional details.

`EVENT_DRAFT.artifact.eventFormat` is `"OFFLINE"`, `"ONLINE"`, or `null`. It is derived from
explicit format or venue wording in the brief; conflicting or unclear wording yields `null` and
adds `eventFormat` to `missingFields`. Online events do not report `venue`, `address`, or `city`
as missing. Populated artifact fields are removed from `missingFields`.

Cloudflare banners use `@cf/black-forest-labs/flux-2-klein-4b` and request native 1280x720 JPEGs.
One scene-writing call returns four distinct art directions; each image request receives its own
direction. Gemini fallback continues to request `16:9`.

Ứng viên DeepSeek: model ID/version và khả năng tool/JSON ghi ở bản 1.0 là thông tin khảo sát cần xác minh lại bằng tài liệu nhà cung cấp và spike trước tích hợp; không coi model ID hoặc quota là cam kết sẵn có. Thinking phải cấu hình explicit theo feature và benchmark; provider mặc định thinking không phải mặc định sản phẩm. JSON mode vẫn phải validate schema/domain và xử lý output rỗng/cắt. Không gửi temperature/top_p tùy tiện nếu provider bỏ qua trong mode đang dùng. Chọn Chat Completions hoặc Responses cho adapter bằng spike nhỏ và contract test; chưa chốt là “chỉ đổi base URL”.

Provider support references (không sao chép SDK code như đã chạy): [models](https://api-docs.deepseek.com/quick_start/pricing/), [tools](https://api-docs.deepseek.com/guides/tool_calls/), [thinking](https://api-docs.deepseek.com/guides/thinking_mode/), [JSON](https://api-docs.deepseek.com/guides/json_mode/). Không lưu bảng giá có thể đổi vào business rule; pricing config có validFrom/To và peak window do operator cập nhật. Chi phí dự trữ dùng worst-case rate theo thời điểm call, output/reasoning/repair/retry và embedding; chưa biết giá fail closed, không tự điền 0.

Config cần khai báo trong `.env.example` không secret: AI_ENABLED, AI_CHAT_ENABLED, AI_RAG_ENABLED, AI_PERSONAL_TOOLS_ENABLED, AI_COPILOT_ENABLED, AI_PROVIDER, AI_MODEL, AI_THINKING_MODE, AI_BASE_URL allowlist, EMBEDDING_PROVIDER/MODEL/DIMENSIONS, AI_DB_*, AUTH_JWKS_URI/ISSUER, service audience, AUTH_INTERNAL_URL, CHAT_INTERNAL_URL, owner internal URLs, worker concurrency/lease/deadline/retries, quota/budget/pricing config ref, retention, log redaction. API keys/service private keys chỉ secret store, không client/VITE_ variable.

Readiness capability-specific: API DB OK nhưng provider unavailable → AI inference degraded, knowledge/history read có thể tiếp tục; worker heartbeat/capacity dùng capabilities/metrics. Health không bắn request billable model mỗi probe. Feature off không làm Chat/Gateway fail cả hệ thống.

## 13. Evidence và checklist contract trước code

- [ ] OpenAPI machine-readable cho public/internal operations release tương ứng, required/nullability/additionalProperties và security scheme; lint + examples/schema parse. Không public internal spec có secret.
- [ ] Chat API.md cập nhật compatibility/type filters; status/socket schemas và AsyncAPI nếu publish event.
- [ ] Collection AI bổ sung vào Postman artifacts hiện có, assertions success/replay/permission/error; dùng secret variables, không thay workspace binding.
- [ ] Permission matrix → test cases AC-01–64 theo slice và các case §9; dependency failures mô phỏng qua api-simulation khi bắt đầu thực thi.
- [ ] Auth delegation, Ticket minimal read, owner create-idempotency và review/snapshot gaps có owner và contract trước mở feature phụ thuộc.
- [ ] DB migrations/rollback plan, index/ACL filter, no cross-DB grants và no raw token in queue được review.
- [ ] Benchmark DeepSeek/embedding tiếng Việt thực, data-processing policy và budget local được chốt; budget production xác nhận ở pha D; không mặc định account/model quota đã sẵn có.

Kiểm chứng endpoint/schema từng slice thực hiện local trước; CI/CD/staging chuyển pha D của plan. Chưa chạy provider/live API hoặc áp migration khi soạn tài liệu này. Lập kế hoạch không tự init/publish Postman workspace hoặc thay cấu hình chạy của dự án.

## 14. Ví dụ response cho contract fixtures

Các ví dụ dùng dữ liệu giả chỉ trong tài liệu/test fixtures, không seed production. Success/replay phải giữ cùng message/run IDs như ví dụ send §3; response replay HTTP 200, không tạo lượt tính quota mới.

**Assistant payload thiếu nguồn** — execution SUCCEEDED, outcome nghiệp vụ khác ANSWERED:

```json
{
  "schemaVersion": 1,
  "turnId": "0d7fb654-a630-41b9-a2b9-6744b07d8df5",
  "runId": "7c2c59d7-77b6-47f8-b537-8930bbd4ba27",
  "outcome": "INSUFFICIENT_EVIDENCE",
  "citations": [],
  "cards": []
}
```

Chat message.body tương ứng giải thích chưa tìm được policy và hướng dẫn hỗ trợ, không để trống answer và không tự giả định được hoàn tiền.

**Validation lỗi HTTP 422:**

```json
{
  "code": "AI_INPUT_INVALID",
  "message": "Nội dung câu hỏi phải từ 1 đến 4000 ký tự.",
  "correlationId": "ai-example-02",
  "details": [{ "field": "body", "reason": "LENGTH_OUT_OF_RANGE" }]
}
```

**Quota lỗi HTTP 429**, kèm `Retry-After` và rate-limit headers/reset metadata theo Gateway policy:

```json
{
  "code": "AI_QUOTA_EXCEEDED",
  "message": "Bạn đã đạt giới hạn sử dụng AI trong kỳ hiện tại.",
  "correlationId": "ai-example-03",
  "details": [{ "field": "quota", "reason": "DAILY_RUN_LIMIT" }]
}
```

**Socket terminal error** — message người dùng đã commit, không phải HTTP 500 giả cho request gửi cũ:

```json
{
  "conversationId": "cae3638c-ac8b-40df-9a64-f51d6ef81303",
  "turnId": "0d7fb654-a630-41b9-a2b9-6744b07d8df5",
  "runId": "7c2c59d7-77b6-47f8-b537-8930bbd4ba27",
  "attempt": 1,
  "status": "FAILED",
  "deliveryStatus": "FAILED",
  "version": 3,
  "updatedAt": "2026-11-10T10:00:50Z",
  "errorCode": "AI_PROVIDER_UNAVAILABLE",
  "retryable": true
}
```

Fixture suite tiếp theo phải thêm RAG success có source refs, unauthorized resource, idempotency mismatch, source withdrawn, schema failure, retry/cancel race và partial handover/schedule save theo AC đã liệt kê. Validate fixture bằng OpenAPI/schema executable khi chúng được tạo; JSON parse đơn thuần chỉ kiểm tra cú pháp.

## 15. Bổ sung contract bắt buộc cho core local

### 15.1 Identity, version và feedback

- Dispatch Chat → AI dùng `Idempotency-Key: chat-run:{runId}`, `operation_key` cùng giá trị. HTTP retry/restart giữ cùng key và normalized body. Manual retry tạo runId mới và tăng attempt, giữ turnId/sourceMessageId. Auto retry provider giữ runId nhưng tăng executionAttempt.
- Conversation response create/detail/list AI phải có `version` integer >=1 và `aiLifecycle`. Archive dùng Conversation.version; retry/cancel dùng RunProjection.version. Mỗi resource CAS/increment trong transaction riêng; event status không tự tăng conversation version trừ khi conversation state thực sự thay đổi.
- GET conversation detail có `activeAiRun: RunProjection|null`; history mỗi user message AI có `aiTurn:{id,currentRun:RunProjection,acceptedMessageId:string|null}` để reload vẫn thấy FAILED/CANCELLED/EXPIRED và retry được khi không còn activeAiRun. Assistant message có AIAnswerPayload. Không chỉ trả active run rồi làm mất trạng thái lỗi của các turn cũ.
- Feedback duy nhất là `POST /api/v1/ai/feedback`, bắt buộc Idempotency-Key. Unique `(requester,runId)`; lần đầu 201, cập nhật 200. Gửi lại cùng key/body trả kết quả operation cũ sau kiểm quyền; khác body cùng key 409. Sửa vote/comment dùng key mới và upsert cùng feedback record; append audit. Không có feedback PUT trong v1.
- RunProjection trả `retryOfRunId:string|null` khi có manual retry. Expired/cancelled generation có input đã purge phải trả 410, không tạo job không có brief.

### 15.2 MVP PUBLIC_RAG khi chưa có Auth delegation

Đây là profile hạn chế được hỗ trợ chính thức, không phải bỏ xác thực. Feature config server chọn `authorizationMode=PUBLIC_RAG|DELEGATED`; client không được chọn mode.

1. Chat xác minh JWT/participant/context khi nhận message, lưu run binding gồm requester, conversation, source message, allowed feature, mode và deadline. Public dispatch §8.3 bổ sung `authorizationMode`; authorizationRef bắt buộc DELEGATED, null ở PUBLIC_RAG.
2. AI gọi `/internal/v1/ai-context` bằng service JWT audience Chat, scope `ai:context:read`, có runId. Chat xác minh principal, registered run, active attempt, deadline, caller owner/participant hiện tại và account/session bằng cơ chế trusted access-check của Auth/Chat đã kiểm chứng. Nếu không kiểm chứng được thì fail closed; không dựa requesterRef từ payload như bằng chứng quyền.
3. Context tối đa 20 messages thuộc chính conversation AI của requester. Không đọc human conversation, private Event knowledge hoặc Order/Ticket; không mang tool results cá nhân từ conversation khác. Context vẫn là dữ liệu riêng: phải có policy gửi provider và redaction, dù knowledge nguồn là public.
4. Chỉ retrieve public approved knowledge; Event public visibility kiểm lại bằng owner access contract. Chưa có owner visibility check thì chỉ mở FAQ nền tảng đã duyệt. Personal tools, private knowledge, owner reports không được fallback sang mode này.
5. Trước result commit/history delivery, Chat recheck quyền hiện tại và source refs; không xác minh được thì suppress/deny. Service identity/JWKS, account revoke check và binding tests vẫn là dependency MVP-1; chỉ Auth execution-grant mới được hoãn.
6. Khi chuyển DELEGATED, chỉ run mới dùng mode mới; run cũ giữ mode đã pin và không được tự mở rộng quyền. Test giả mạo requester, wrong service audience, run không đăng ký, user bị khóa và grant/profile downgrade đều phải bị chặn.

### 15.3 Progress và recovery

Bổ sung NEW `POST /internal/v1/ai-progress` tại Chat, chỉ AI service principal, không public:

`{schemaVersion:1,eventId,runId,turnId,attempt,executionStatus:"RUNNING",executionVersion,occurredAt,correlationId}`; Idempotency-Key=eventId. AI persist progress outbox cùng state change. Chat kiểm run binding/attempt, bỏ qua executionVersion cũ hoặc duplicate; trả `200 {accepted,projectionVersion,reasonCode?}`. Chat tự cấp projectionVersion rồi phát `ai:status`, không dùng AI executionVersion ghi đè Chat version.

Terminal chỉ qua ai-results; progress đến sau cancel/terminal được ACK ignored, không mở lại run. Internal GET run trả executionStatus/executionVersion và safe delivery metadata để reconciliation sửa progress bị mất, không tự commit answer qua GET. Pending result vẫn qua durable result outbox. Polling FE dừng terminal nhưng luôn sync history khi terminal/reconnect để lấy accepted message.

### 15.4 Schemas còn dùng chung

- `ConversationAI`: id, type=AI_CHAT, context|null, locale, aiLifecycle, version, createdAt, updatedAt. Detail/list giữ wrapper Chat hiện có; chỉ bổ sung schema AI theo type.
- `Handover`: operationId, sourceConversationId, targetConversationId|null, targetMessageId|null, messageSent, status, version, errorCode|null. GET luôn đọc operation, không gửi lại message.
- `CapabilityResponse.limits`: messageMaxChars, briefMaxChars, maxActiveRunsPerUser, pollingInitialMs, pollingMaxMs; quota thực tế lấy usage endpoint. Không đưa secrets, internal URLs hoặc quyền toàn hệ thống vào limits.
- `reasonCode` feedback: INCORRECT, IRRELEVANT, MISSING_SOURCE, UNSAFE, OTHER; optional; comment <=1000. Knowledge `sourceType` theo Business §8; enum scope/locale cố định theo business spec.
- Schemas constraints generation là discriminated union theo type, reject unknown fields. Length/maxItems theo Business §16 và output §6; constraints thời gian RFC3339, timezone IANA; dates không được giả tạo để qua owner validation.
- Mọi async 202 có Location đúng GET public đã khai báo; không trả Location internal. Generation/report/job polling có version, timestamps và errorCode/retryable; result null trước success.

## 16. Owner contracts phải chốt trước feature phụ thuộc

Các shape sau là yêu cầu integration tối thiểu, chưa khẳng định endpoint tồn tại. Owner công bố OpenAPI của mình; tên path đề xuất §8/10 có thể đổi trước implementation nhưng phải cập nhật toàn bộ consumer/fixture.

| Owner capability | Request tối thiểu | Response/validation tối thiểu |
|---|---|---|
| Auth register intent | Service identity + user token chỉ trong memory; runId, feature, resource constraints, deadline | authorizationRef, expiresAt, allowedScopes; kiểm user/session, cấm scope expansion |
| Auth issue grant | authorizationRef, runId, audience, scopes | grantToken, expiresAt; no-store, memory only; audience đơn và không vượt intent |
| Auth introspect/revoke | ref + service identity; revoke reason/key | active, subjectRef, accessVersion, expiresAt; revoke idempotent; không raw token response |
| Event access decision | eventId, action, trusted caller identity/grant | allowed, safe reasonCode, visibility, ownerRef nếu được phép, revision, checkedAt; deny không lộ private metadata |
| Order/Ticket minimal reads | Grant + filters hoặc resourceId; cursor/limit <=10 | items hoặc detail whitelist §10, hasMore/nextCursor, asOf; owner authorization trước đọc/trả |
| User consent read | Caller hoặc grant user-purpose ai-personalization | enabled, policyVersion, version, changedAt; unknown mặc định disabled |
| User consent write | enabled, policyVersion, expectedVersion, Idempotency-Key | Consent record; 409 revision conflict; outbox invalidation không chứa purchase history |
| Review export | eventId, from/to, cursor/limit, snapshotRef? | items whitelist, nextCursor, sourceWatermark, snapshotRef, excludedCount nếu policy cho phép; stable pagination và delete invalidation |
| Sales snapshots | eventId, ticketTypeIds, from/to, cursor | timezone, metricDefinitionVersion, sourceWatermark, items daily sold/reserved/available/capacity/price/promotion/refund/cancel, missingDates; không backfill bằng số giả |
| Pricing policy/current state | eventId/ticketTypeId, owner identity | currentPrice/currency, ownerVersion, policyVersion, floor/ceiling, maxChangePercent, cooldownUntil, sale window/status, asOf |
| Event/schedule save | Owner DTO đã xác minh + operation key; update expectedRevision; schedule clientItemId | event/item IDs, revision, replay semantics; timeout reconciliation bằng operation key; từng item idempotent |

Consent read path đề xuất `GET /api/v1/users/me/ai-personalization-consent`; AI worker dùng owner internal grant-compatible read. Write là PUT §7 và vẫn yêu cầu key theo rule mutation mới. Consent event invalidates derived profile ngay; nếu chưa có event phải current-read trước personalization, không tin cache stale.

Review/snapshot watermark phải có endpoint hoặc current revision read để xác định report STALE; không chỉ gắn watermark lúc tạo rồi không kiểm lại. Snapshot pagination ổn định trong một export. Owner quyết định có lưu snapshot ở domain hay trả dữ liệu để AI lưu derived dataset; không truy cập DB chéo.

Price apply §10 cần provenance lookup: NEW internal AI `GET /internal/v1/pricing-suggestions/{id}/validation`, chỉ Ticket principal audience/scope riêng; input bind ticketTypeId/eventId và trusted acting-user reference. AI xác minh requester/resource và trả suggestionId, suggestedPrice/currency, ownerVersion/policyVersion, validUntil, dataStatus, sourceWatermark. Không trả raw prompt/forecast private ngoài nhu cầu. Ticket vẫn tự kiểm current quyền/policy/expiry; lỗi dependency fail closed. Chốt schema trước mở nút Apply.

## 17. AI-assisted human chat và Mobile

### 17.1 P10 — Private reply suggestions

Owner Chat public qua Gateway, base `/api/v1/chat/conversations/{id}`:

| Endpoint NEW | Input | Output |
|---|---|---|
| `POST /ai-suggestions` | key; `{sourceMessageId,instruction?,locale}`; instruction <=2000 | 202 Suggestion + Location; current participant có quyền reply, policy/provider consent hợp lệ |
| `GET /ai-suggestions/{suggestionId}` | requester và current participant | 200 Suggestion; người khác kể cả cùng conversation không đọc được |
| `POST /ai-suggestions/{suggestionId}/cancel` | key; `{expectedVersion}` | 200 Suggestion; CAS theo state |
| `POST /ai-suggestions/{suggestionId}/send` | key; `{expectedVersion,expectedContextSeq,body,confirmed:true}` | 201 `{message,suggestionId}` hoặc 200 replay; transaction commit message + suggestion sent marker |

Suggestion: `{id,conversationId,requesterRef,status,version,contextSeq,createdAt,expiresAt,body:null|string,errorCode:null|string,sentMessageId:null|string}`. status QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED/EXPIRED/SENT; TTL 15 phút từ creation, không vượt quyền/context hiệu lực. Body chỉ trả requester sau success, không socket broadcast vào human room; client polling cùng recovery policy. Cancel chỉ trước success; success có thể bỏ qua cho hết TTL. Failed/expired tạo suggestion mới bằng key mới sau user action, không tự retry vô hạn.

Generation chạy bằng durable AI job và DELEGATED context authority, Chat giữ private transient suggestion theo TTL; không chèn draft vào canonical messages. Chat chỉ cấp history caller được xem, source phải thuộc conversation, không contact list/attachment secrets. Không dùng PUBLIC_RAG mode để lấy human history. Trong v1 chỉ đề xuất text; không tự gọi write tools.

Send dùng body người dùng đã review/edit, kiểm length/moderation/quota/stage/participant theo human message rules hiện có. expectedContextSeq khác current conversation seq → 409 AI_SUGGESTION_STALE; FE reload và yêu cầu review lại, không silent send. Chỉ một sentMessageId/suggestion; khác key sau đã SENT trả 409 AI_SUGGESTION_ALREADY_SENT. Replay cùng key/body trả message cũ sau kiểm quyền. Sender là người xác nhận, không AI_ASSISTANT; AI draft không kích hoạt read/unread/SLA/notification. Chỉ human message đã commit mới kích hoạt các flow đó.

Conversation HUMAN_CHAT không tự đổi type vì có suggestion. Nếu dùng discriminator AI_ASSISTED_HUMAN_CHAT trong persistence, phải explicit migration/feature policy và giữ nguyên human participants/quota/stage; wire compatibility và filters phải được test. API trả capability aiAssistedReply để FE biết có thể yêu cầu suggestion.

### 17.2 M1 — Mobile contract reuse

Mobile dùng public APIs Chat/AI giống Web qua Gateway, schema version/seq string/idempotency giữ nguyên. Không tạo internal endpoint hoặc provider credential dành riêng Mobile. UI models độc lập DTO; deep-link route keys map sang màn native và owner API recheck quyền.

Khi background/offline, dừng polling; foreground/reconnect lấy conversation + history sinceSeq, dedup IDs, sync run projection và revalidate các message đang hiển thị hoặc trong cache theo mục History redaction. HTTP cancel không phải server cancel. Local draft/outbox nếu lưu phải dùng storage policy an toàn, không lưu token/QR/private tool payload dạng rõ; resend dùng cùng clientMessageId đến khi biết kết quả. Không tự gửi lại bằng ID mới sau app restart. Push nếu được bổ sung chỉ chứa safe reference, không private answer/QR; không là dependency bắt buộc của AI Chat v1.

## 18. Contract verification local và gate deployment

- Mỗi slice tạo OpenAPI cho public/internal endpoints và executable socket schemas trước implementation; required/nullability/enums/format/security/additionalProperties đầy đủ. Fixtures parse thôi chưa đủ: validate bằng schema và chạy provider/consumer contract tests.
- Local suite phải có same-key replay/body conflict, manual retry run mới, conversation-vs-run version, feedback update, PUBLIC_RAG access/revoke, progress reorder, terminal races, failed-turn reload, owner gaps và private suggestion isolation.
- Kiểm tra Gateway không route `/internal/**` lẫn `/api/v1/internal/**`; service port không được coi là API public. Local integration gọi internal trực tiếp chỉ với đúng service auth để test.
- Lưu commands/results/contract version theo Plan §20, không cần CI để đánh dấu LOCAL_VERIFIED. Pha D chạy lại checks trong CI/staging, kiểm config/secrets/route flags và production deployment riêng.
- Các endpoint/schema mới trong §15–17 vẫn là thiết kế. Chưa có code/evidence thì không đánh dấu checklist §13 đã đạt.


### 18.1 Error và dữ liệu cho assisted reply

Bổ sung catalogue: 409 `AI_SUGGESTION_STALE` (reload context, review lại), 409 `AI_SUGGESTION_ALREADY_SENT` (mở sentMessageId nếu còn quyền), 410 `AI_SUGGESTION_EXPIRED` (tạo suggestion mới sau user action). Không retry bằng quyền khác; input/schema/quota/provider errors dùng §9.

Chat cần private `ai_reply_suggestions` với id, requester, conversation, source message, context seq, run ref, status/version, encrypted transient body, expiresAt và sentMessageId. Unique sentMessageId; send message + SENT marker trong một transaction. Outbox/inbox/lease áp dụng như core; draft purge sau send/cancel/expiry theo policy, metadata audit giữ tối đa retention đã chốt. Public history không serialize bảng draft. Internal result routing bind feature=HUMAN_REPLY_SUGGESTION và suggestionId, không chạy nhánh insert AI_ASSISTANT canonical answer của AI_CHAT. Gate P10 yêu cầu executable internal schema riêng và test không lẫn hai loại result.

### P0 — DocumentSummary

GET /knowledge/documents chỉ trả metadata id, title, sourceType, scope, eventId, documentVersion, version, approvalStatus, indexStatus, isActive, effectiveFrom, effectiveTo, locale, createdAt và updatedAt. Không chứa ownerRef, text, checksum hay reviewReason. Khi REJECTED, FE hiển thị trạng thái và người có quyền mở DocumentDetail để xem reviewReason. Backend lọc theo quyền hiện tại trước phân trang; không trả metadata ngoài phạm vi caller.

### P0 — Status/error/retry và giao thức nội bộ đã chốt

| Execution status | errorCode / retryable | Hành vi FE và backend |
|---|---|---|
| QUEUED, RUNNING | Không phải terminal result | Hiển thị đang xử lý; không retry trong khi còn active. |
| SUCCEEDED | Không có errorCode hoặc retryable trong result; có answer, outcome, citations, cards, contentAccessRefs | Đồng bộ history; không tạo bubble từ status trước khi Chat commit. Không regenerate answer thành công. |
| CANCELLED | AI_CANCELLED, retryable=false | Hiển thị đã hủy; user muốn tiếp tục phải gửi yêu cầu mới rõ ràng. |
| EXPIRED do hết deadline | AI_TIMEOUT; retryable do backend đánh giá | Không giao answer hết hạn; retry thủ công chỉ khi quyền/context và giới hạn còn hợp lệ. |
| FAILED do timeout dependency trước deadline tổng sau khi hết retry | AI_TIMEOUT; retryable theo nguyên nhân và policy | Timeout dependency không tự biến trạng thái thành EXPIRED. |
| FAILED do provider tạm thời | AI_PROVIDER_UNAVAILABLE; retryable theo policy | Hiển thị lỗi an toàn; retry thủ công chỉ nếu backend cho phép. |
| FAILED do output không hợp lệ | AI_OUTPUT_INVALID; retryable theo policy | Không render output lỗi; chỉ cho retry giới hạn nếu được phép. |
| FAILED do mất quyền/context | AI_CONTEXT_REVOKED, retryable=false | Không gửi nội dung; không retry trước khi quyền khôi phục. |
| FAILED do budget không khả dụng | AI_BUDGET_UNAVAILABLE; retryable theo policy và cấu hình | Hiển thị lỗi an toàn; không dùng quyền khác để vượt giới hạn. |

FAILED, CANCELLED và EXPIRED phải có errorCode và retryable; không chứa answer, outcome, citations, cards hoặc contentAccessRefs. FAILED dùng mã lỗi an toàn theo nguyên nhân, không dùng AI_CANCELLED. retryable=true chỉ là gợi ý: backend kiểm lại quyền, context, quota, deadline và trạng thái turn khi retry. Manual retry tạo runId mới, attempt tăng, giữ turnId; không mở lại run cũ. Chi phí provider vẫn có thể phát sinh.

#### History redaction và realtime

Nếu caller còn quyền conversation nhưng assistant message dùng nguồn bị thu hồi hoặc mất quyền, Chat trả message với ID và seq cũ, body=null, payload=null và contentStatus=REDACTED. FE tự hiển thị thông báo nội dung không còn khả dụng. Không thay execution status của run đã hoàn thành. Nếu caller mất quyền conversation, từ chối truy cập và không trả metadata message. Preview, search snippet và cache liên quan phải được xóa hoặc che ngay.

Socket message:redacted cho AI dùng payload an toàn {conversationId,messageId,contentStatus:"REDACTED"} đến participant hiện tại; không chứa answer hoặc preview. FE xóa nội dung đã hiển thị và cache. Không thay đổi ngầm contract message:redacted của human Chat.


**Recovery sau mất kết nối / foreground:** `sinceSeq` chỉ đồng bộ message mới, không phát hiện redaction của message có seq cũ. Trước khi sử dụng lại nội dung AI đang hiển thị hoặc được cache, FE phải revalidate các message đó qua history Chat có kiểm quyền hiện tại, lấy các trang bao phủ những message liên quan; không chỉ gọi `sinceSeq`. Khi đang revalidate hoặc request lỗi/offline, không dùng lại nội dung cache chưa được xác minh. Nếu conversation không còn quyền, xóa nội dung và metadata khỏi view/cache theo policy. Việc revalidate phải lấy response mới từ server, không dùng bản HTTP cache cũ.

Với cùng message ID, `REDACTED` luôn thắng `AVAILABLE` đến muộn: sau khi nhận redaction qua socket hoặc revalidation, FE xóa body, payload, preview và search snippet liên quan, ghi nhớ trạng thái redacted trong phiên và không khôi phục từ response/cache cũ. Request khởi tạo trước lần reconnect/foreground mới không được xác nhận lại nội dung cache sau lần đó; FE phải loại response quá hạn hoặc bảo đảm thứ tự tương đương. Chưa quy định cơ chế unredact: muốn khôi phục nội dung cùng message ID cần contract/revalidation được chốt riêng. Không thay execution status của run. Điều này áp dụng cả Web và Mobile; cần test mất socket lúc thu hồi nguồn và response AVAILABLE cũ đến sau redaction. Test mô hình contract không thay integration test FE/Chat qua Gateway.

#### Context và delegated grant

MVP-1 contextRefs là mảng tối đa một object {type:"EVENT",eventId:opaque string}; không có Event là []. Reject unknown fields và eventId rỗng. Chat xác minh context và bind vào conversation/run; worker không được thay hoặc mở rộng context. Biết eventId không cấp quyền đọc. Đổi Event tạo conversation mới; Order/Ticket hoặc nhiều Event cần contract phiên bản sau.

Service JWT truyền qua Authorization: Bearer. Khi run DELEGATED, execution grant truyền riêng qua X-AI-Execution-Grant; backend bắt buộc kiểm tra cả service identity lẫn grant audience/scope/requester/run/resource/expiry. PUBLIC_RAG dùng service JWT và kiểm tra server-channel theo §15.2; không fallback nếu thiếu grant. Token chỉ trong memory request, không ghi DB/queue/outbox/log/trace. App, proxy và tracing redact header; Gateway không chuyển header này từ client public; kết nối mang token dùng TLS. OpenAPI mô tả cả hai security schemes; authorizationMode do server bind quyết định, không do client chọn.

#### ACK Chat → AI

POST /internal/v1/runs/{id}/ack trả HTTP 200 {resultEventId,deliveryStatus}, deliveryStatus chỉ COMMITTED hoặc SUPPRESSED. AI kiểm service identity, quyền gọi và binding runId/resultEventId. Replay cùng key/body trả cùng kết quả sau kiểm quyền; cùng key khác body trả 409 IDEMPOTENCY_CONFLICT. Lưu ACK và purge-start trong cùng transaction; replay không gia hạn purge hay lặp side effect. Giữ metadata ACK/idempotency theo retention sau xóa body. ACK chỉ chứng nhận Chat đã xử lý kết quả, không chứng nhận user đã đọc.
