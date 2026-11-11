# Kế hoạch xây dựng AI Service và tích hợp Frontend — Prestige Planner

> **Quyết định P0, 11/11/2026:** Provider inference là DeepSeek, model cấu hình ban đầu `deepseek-flash`; embedding chưa chốt. Khả năng truy cập API, benchmark tiếng Việt, tool calling, JSON, latency và usage accounting đều NOT_VERIFIED; chưa đánh dấu production-ready. Local không áp trần tổng chi phí phát triển/test, nhưng vẫn xây usage/cost tracking và budget cấu hình được, cùng timeout, token/retry limits và concurrency. Sử dụng cùng logic cho local và production. Quyết định này thay các mô tả trước đó coi provider/model hoàn toàn chưa chọn.


Ngày lập/cập nhật: 10/11/2026. Phiên bản thiết kế 1.1. Trạng thái: bộ kế hoạch và đặc tả đích cho BE + FE, chưa phải API đã tồn tại hoặc bằng chứng nghiệp vụ đã chạy.

Bộ tài liệu triển khai gồm ba phần, phải đọc cùng nhau:

1. **File này:** kiến trúc, phạm vi, thứ tự thực hiện, dependency, kiểm thử và release.
2. **[AI_SERVICE_BUSINESS_SPEC.md](AI_SERVICE_BUSINESS_SPEC.md):** actor/permission matrix, BR-01–10, UC-01–13, luồng chính/ngoại lệ, dữ liệu, màn hình, giới hạn và AC-01–64 theo phạm vi từng pha.
3. **[AI_SERVICE_API_CONTRACT.md](AI_SERVICE_API_CONTRACT.md):** request/response/validation, endpoint public/internal, state machine, owner API mapping/gap, data model, auth và provider integration.

Tên file hiện tại có cả AI_SERVICE và FE vì phạm vi bao gồm **AI Backend, thay đổi tích hợp Chat/Gateway/owner services và Frontend Web**. Không chỉ là kế hoạch FE. Kế hoạch chính toàn hệ thống vẫn giữ nguyên; bộ tài liệu này cụ thể hóa phần AI. Các chi tiết triển khai mới là mặc định thiết kế đề xuất; không coi là quyết định sản phẩm đã được nhóm duyệt.

Quyết định triển khai: xây dựng và kiểm thử local trước; khi khoảng 80–90% hệ thống ổn định mới làm CI/CD và deployment. Đây là mốc lập lịch, không phải tỷ lệ test pass. Không hoãn security/contract/kiểm thử. Điều kiện migration của plan tổng giữ nguyên.

Quy ước: Business Spec quyết định hành vi và AC; API Contract quyết định wire schema/status/identity; Implementation Plan quyết định thứ tự/gate. Xung đột phải sửa đồng bộ trước code. Endpoint NEW/GAP là thiết kế, không phải API đang chạy.

## 1. Cơ sở và mục tiêu

Kế hoạch này cụ thể hóa `prestige-planner-workstream-b-development-plan.md`, đặc biệt §11–12, §14–19, §20.1, §22–23. Không thay đổi phạm vi hoặc điều kiện bắt đầu của kế hoạch chính.

Mục tiêu: cung cấp Prestige Planner AI trên Web với hội thoại thật, câu trả lời dựa trên nguồn được phép, tra cứu nghiệp vụ đúng quyền và công cụ hỗ trợ Organizer có bước xem trước. Mỗi giai đoạn phải có luồng BE → Gateway → FE và bằng chứng kiểm thử.

Các mốc sản phẩm:

- **MVP-1:** Attendee đăng nhập, hỏi FAQ/chính sách sự kiện bằng RAG, xem nguồn, mở lại hội thoại, retry khi lỗi.
- **MVP-2:** thêm tra cứu Event/Order/Ticket bằng tool chỉ đọc, handover sang người hỗ trợ.
- **Release Organizer:** tạo nội dung/bản đề xuất có cấu trúc, xem trước và áp dụng vào form; lưu bản nháp bằng API Event hiện có khi người dùng xác nhận.
- **Các release tiếp theo:** recommendation, sentiment, forecasting và gợi ý giá. Không coi các phần này hoàn thành chỉ nhờ gọi LLM.

## 2. Hiện trạng đã kiểm tra và giới hạn khảo sát

| Phần | Hiện trạng | Hệ quả |
|---|---|---|
| AI BE | Python 3.12, FastAPI; health, correlation ID, logging, Prometheus; chưa có business API, provider, DB hoặc worker AI | Mở rộng skeleton hiện có |
| Chat BE | Node/Express, PostgreSQL, Socket.IO, Redis, Kafka, outbox/inbox; có human chat và kiểm tra participant | Bổ sung AI chat vào Chat Service, không xây kho hội thoại thứ hai |
| Chat schema | Có `type` mặc định `HUMAN_CHAT`, nhưng còn `organizer_id`, `context_id`, `pair_key`, stage và participant theo human chat | Có trường type không có nghĩa đã hỗ trợ AI; cần migration và rà soát query/lifecycle |
| Gateway | Có route flag cho `/api/v1/chat/**`, Socket.IO và `/api/v1/ai/**`; AI flag mặc định false trong YAML | Phải kiểm tra cấu hình runtime; chỉ mở route phù hợp khi contract sẵn sàng |
| FE | React 19, Vite, Axios, Socket.IO client; có shared ChatPage và trang Chat theo role | Tái sử dụng hạ tầng auth, chat và recovery |
| FE auth | `src/lib/axios.js` dùng Gateway, access token trong bộ nhớ, refresh cookie HttpOnly, JSON timeout 15 giây | Không đưa API key/model credential vào FE; gửi chat trả về sớm và xử lý AI bất đồng bộ |
| FE AI hiện có | `generateAiAdvice` trong OrganizerEventsPage tạo lời khuyên bằng rule theo số vé bán | Thay hoặc ghi nhãn đúng bản chất; không trình bày rule như AI inference thật |
| Hạ tầng | Compose có AI profile và health check; cấu hình AI hiện tại chưa có DB/vector/worker | Bổ sung tài nguyên theo từng giai đoạn, không reset volume |

Khảo sát BE ở worktree `feature-ai-service`; FE ở `D:/prestige-planner/prestige-planner-frontend`. Kế hoạch chính được đọc từ bản backend gốc trên ổ D:. Chưa kiểm chứng migration DoD, runtime flags, E2E hiện tại, toàn bộ API owner hoặc chất lượng dữ liệu. Các nội dung dưới đây là thiết kế đích cần chốt bằng contract, không phải khẳng định hệ thống đã hỗ trợ.

## 3. Điều kiện bắt đầu và quyết định ban đầu

Theo kế hoạch chính, chỉ bắt đầu implementation Workstream B sau khi Roadmap A đạt DoD. Bước đầu là kiểm tra bằng chứng: service độc lập, FE chỉ qua Gateway, ownership DB, backfill/rollback, monolith đã loại bỏ và contract baseline. Nếu chưa đạt, hoàn thiện thiết kế/backlog trước và ghi rõ phần implementation chưa được mở.

Các quyết định đề xuất để bắt đầu với phạm vi nhỏ:

| Quyết định | Phương án đề xuất | Điều kiện chốt |
|---|---|---|
| Model | Một provider thật cho release đầu; DeepSeek V4.1 Flash là ứng viên theo trao đổi, chưa chốt; interface tách khỏi SDK | Benchmark tiếng Việt/tool/JSON, latency, cost và chính sách dữ liệu; embedding chọn riêng; xem contract §12 |
| DB AI | PostgreSQL `ai_db`, role riêng; pgvector trong DB thuộc AI | Xác minh image/extension/backup phù hợp; không đọc DB service khác |
| Worker | Process AI worker riêng, job bền vững trong PostgreSQL; claim bằng lease, retry có giới hạn | Không coi FastAPI BackgroundTasks hoặc Redis pub/sub là hàng đợi bền vững |
| Chat realtime | REST nhận tin + Socket.IO báo trạng thái và assistant message hoàn chỉnh | MVP chưa cần token streaming; có polling và reconnect recovery |
| Dữ liệu RAG | FAQ/chính sách đã được duyệt, nội dung Event được phép công bố | Chỉ dùng nguồn có owner, version, quyền truy cập và quy trình gỡ bỏ |
| Đăng nhập | MVP yêu cầu đăng nhập | Guest chat tách backlog riêng, có quota/chống abuse trước khi mở |
| Write tool | MVP không có write tool tự động | Copilot sinh đề xuất; FE áp dụng vào form rồi dùng API owner khi xác nhận |

Không triển khai nhiều provider, agent framework phức tạp hoặc model tự host ngay trong MVP. Hướng đích là LLM có sẵn + RAG + Tool Calling, không tự train LLM từ đầu. Abstraction vẫn cho phép bổ sung sau. Cấu hình model/embedding qua environment; không ghi cứng tên hoặc giá model vào nghiệp vụ. Recommendation/forecasting dùng baseline/phương pháp đánh giá riêng, không lấy số model tự sinh làm dự báo đã được kiểm chứng.

## 4. Kiến trúc và ownership

```text
Web React
  → Gateway (JWT, route policy, rate limit)
    → Chat Service (conversation, user/assistant messages, participant, run projection)
      → outbox + dispatcher → AI internal API → durable AI jobs → AI worker
                                      ├─ provider adapter
                                      ├─ RAG / ai_db + vector index
                                      └─ allowlisted tools → Event / Order / Ticket APIs
      ← AI result outbox / authenticated delivery ← worker
    → Socket.IO message:new / ai:status → Web

Web Organizer/Admin → Gateway → AI APIs (generation, knowledge, usage)
Web Organizer → Gateway → Event API (save draft after user confirmation)
```

- **Chat:** canonical history; quy định ai được xem cuộc hội thoại; thứ tự message; một assistant message được commit trước khi phát realtime; gắn citation/card vào message payload để mở lại còn đầy đủ.
- **AI:** run/job, prompt version, retrieval trace, tool metadata, usage, knowledge index và generation artifact. Không giữ kho hội thoại trùng Chat. Context lấy từ Chat có giới hạn và không lưu toàn bộ prompt/output mặc định trong log.
- **Owner service:** dữ liệu nghiệp vụ, kiểm tra quyền và state transition. Giá, số vé còn lại, trạng thái đơn/vé lấy qua tool live, không xem vector index là nguồn sự thật.
- **Gateway:** public entry point; block `/internal/**`, `/api/v1/internal/**` và operational endpoints từ Internet; AI timeout không được làm chậm human chat.
- **FE:** hiển thị, nhập liệu, preview, xác nhận; không tự quyết định quyền hoặc giá; không gọi provider hoặc cổng nội bộ.

### 4.1 Luồng một lượt AI chat

1. FE tạo/mở AI conversation qua Chat; chọn Event context nếu cần.
2. FE gửi user message bằng `clientMessageId` ổn định qua Gateway.
3. Trong một transaction, Chat lưu message, tạo AI turn projection và outbox. API trả message cùng trạng thái `QUEUED`, không chờ model.
4. Dispatcher gửi AI run request với key `chat-run:{runId}`. Retry truyền tải giữ nguyên key/body và trả cùng run; retry thủ công tạo runId/attempt mới nên có key mới. Không dùng riêng message ID cho nhiều attempt.
5. Worker nhận lease, kiểm tra deadline/quota/quyền hiện tại, lấy context giới hạn từ Chat, retrieve nguồn hoặc gọi tool được phép, sau đó sinh và validate output.
6. AI lưu terminal result ngắn hạn và result outbox cùng transaction. Dispatcher gửi kết quả đến Chat bằng service authentication, retry có backoff.
7. Chat đối chiếu run, conversation, source message, trạng thái hiện hành; transaction ghi assistant message và cập nhật turn. Unique `accepted_answer_turn_id` ngăn hai accepted answer cho cùng turn, kể cả khác run/attempt.
8. Sau commit, Chat phát `message:new` và `ai:status`. FE merge theo ID/seq; reconnect lấy message qua `sinceSeq` và lấy run projection bằng REST.

MVP chỉ cho một turn chưa kết thúc trong một AI conversation. Tin tiếp theo khi đang xử lý trả `409 AI_TURN_IN_PROGRESS`; FE vẫn giữ draft người dùng. Các conversation khác hoạt động độc lập.

### 4.2 Failure, retry và hủy

- AI state: `QUEUED → RUNNING → SUCCEEDED | FAILED | CANCELLED | EXPIRED`. Chat theo dõi thêm delivery `PENDING | COMMITTED | SUPPRESSED | FAILED`; AI SUCCEEDED chưa có nghĩa message đã hiện trên FE.
- Worker crash: lease hết hạn cho phép nhận lại. Retry chỉ lỗi tạm thời; có deadline tổng và số lần tối đa. Không tự retry thao tác có side effect không có idempotency.
- Callback/result gửi trùng hoặc đảo thứ tự không làm terminal state lùi và không tạo message trùng. Có reconciliation job cho run hoàn tất nhưng Chat chưa commit result.
- Retry thủ công tạo attempt mới liên kết turn gốc bằng key mới; retry request trùng trả cùng attempt. Chỉ attempt hiện hành được commit thành assistant answer.
- Cancel là best effort đối với provider, nhưng Chat phải chặn kết quả đến muộn; UI hiển thị trạng thái terminal đã thống nhất. Token đã dùng vẫn tính usage.
- JWT hết hạn, role/participant bị thu hồi hoặc tài liệu bị gỡ trong lúc chạy: kiểm tra lại trước khi đọc tool/context và trước khi giao nội dung cho người dùng; fail closed nếu không xác minh được.

Định danh và quy tắc race chi tiết theo contract §8: `turnId` ổn định theo user message, manual retry tạo `runId` mới với attempt tăng; auto retry provider chỉ tăng executionAttempt. Chat quyết định cancel-vs-result bằng CAS, tách AI execution terminal khỏi Chat deliveryStatus. Không hứa exactly-once provider billing; chỉ bảo đảm tối đa một accepted assistant answer/turn bằng constraint và dedup.

## 5. Bảo mật và xác thực liên service

- Gateway và AI/Chat xác minh issuer, signature, expiry, access-token type cùng claims theo Auth contract; cache JWKS có giới hạn, hỗ trợ rotation.
- Không tin `userId`, `role`, `organizationId` trong body FE. Không dùng service token chung như quyền truy cập mọi tài khoản.
- **Đây là dependency bắt buộc của pha 0:** thống nhất cơ chế delegated authorization cho worker bất đồng bộ. Đề xuất execution grant ngắn hạn do thành phần xác thực tin cậy cấp, bind `requester`, tenant, conversation/run, audience, allowlisted scope và expiry. Grant mới được cấp/kiểm tra tại execution; owner service kiểm tra quyền hiện tại.
- Không đưa bearer/refresh token vào Kafka, job payload, outbox hoặc log. Job chỉ giữ ID. Nếu cơ chế delegation/revalidation chưa triển khai được, chưa mở personal-data tool; MVP-1 chỉ dùng nguồn public đã duyệt và context Chat đúng participant.
- Chat→AI và AI→Chat có service authentication độc lập, audience riêng, rotation và authorization theo endpoint. Callback phải đối chiếu run đã đăng ký, không nhận nội dung assistant do client tự xưng là AI.
- Read tool allowlist và write tool allowlist riêng; validate arguments trước thực thi; owner xác nhận quyền truy cập từng resource. Không cho model tự chọn arbitrary URL/SQL.
- RAG/tool output là dữ liệu không đáng tin cậy, không được ghi đè system instruction. Test prompt injection và exfiltration; không chỉ dựa vào một system prompt.
- Redact PII/secret theo field; không gửi QR token/secret, password, OTP, payment credential, header auth đến model. Không log raw prompt/output theo mặc định.
- Consent cho cá nhân hóa; xóa tài khoản/tài liệu kéo theo xóa hoặc vô hiệu dữ liệu AI liên quan theo retention policy. Cache key phải chứa phạm vi quyền và version.

## 6. RAG và quản lý dữ liệu

Pipeline: nguồn được duyệt → kiểm tra quyền/loại/kích thước → normalize/parse → chunk → embedding → index theo version → đánh giá → chuyển active version.

- MVP ingest text/Markdown có kiểm soát và dữ liệu Event qua API; PDF/OCR và URL tự do để release sau. Không cho tải URL tùy ý gây SSRF.
- Metadata bắt buộc: `documentId`, `sourceType`, `sourceId`, `sourceVersion`, `eventId`, `organizationId` nếu có, visibility, owner, approval status, checksum, thời gian hiệu lực và thời gian index.
- Chỉ retrieve nguồn đang active, còn hiệu lực và caller được xem. Filter quyền trước khi đưa chunk vào prompt, không lọc sau khi model đã đọc.
- Khi đổi ACL/unpublish/delete: vô hiệu retrieval ngay bằng metadata/access check; xóa vector theo job idempotent. Không chờ re-embedding mới chặn truy cập.
- Event/source update dùng event/outbox nếu contract đã có; nếu chưa, dùng polling API theo version với watermark/reconciliation. Không tự giả định đã có Kafka event cần thiết.
- Nội dung thiếu hoặc nguồn mâu thuẫn: trả lời thiếu thông tin, nêu nguồn/phiên bản hoặc hướng dẫn liên hệ. Không tự bịa chính sách hoàn tiền.
- Citation do server dựng từ chunk hợp lệ: ID, tiêu đề, đoạn trích được phép và route nội bộ; không tin URL model tự sinh. Mở citation phải kiểm tra quyền lại.
- Embedding model/dimension/version ghi trên index. Thay model cần index mới và cutover có rollback; không trộn vector khác dimension.
- Source deleted: lịch sử Chat có thể giữ citation ID nhưng không tiếp tục lộ excerpt đã bị thu hồi; cần kiểm tra/redact payload khi đọc lịch sử theo policy.

Các bảng AI dự kiến: `ai_runs`, `ai_jobs`, `ai_run_attempts`, `ai_tool_calls`, `ai_usage_events`, `ai_budget_reservations`, `prompt_versions`, `knowledge_documents`, `knowledge_chunks`, `ingestion_jobs`, `ai_result_outbox`, `ai_feedback`, `generation_artifacts`. Migrations riêng cho `ai_db`; không tạo bảng AI trong `chat_db`.

Run chỉ lưu metadata và transient result cần giao lại; xóa transient context/result sau ACK + retention ngắn đã chốt. Nội dung knowledge có retention riêng. Audit lưu IDs, version, trạng thái và dữ liệu đã redact; không dùng audit làm bản sao hội thoại.

## 7. API contract đề xuất

Đường dẫn sau là **tổng quan**; endpoint, schema bắt buộc, workflow version/review/activate, endpoint cho các release sau và status được đặc tả tại [API contract §1–10](AI_SERVICE_API_CONTRACT.md). OpenAPI machine-readable và tương thích Chat API là deliverable trước implementation endpoint tương ứng. Giữ snake_case của Chat message DB/API và camelCase wrapper hiện có; mapper FE phải rõ ràng, không đổi hàng loạt human chat.

### 7.1 Public qua Gateway

| Method / path | Owner | Ý nghĩa / quyền |
|---|---|---|
| `GET /api/v1/ai/capabilities` | AI | Feature khả dụng theo caller, không lộ secret/provider credential |
| `POST /api/v1/chat/ai/conversations` | Chat | Tạo AI_CHAT; optional Event context được validate; idempotency key |
| `GET /api/v1/chat/conversations?type=AI_CHAT` | Chat | Mở rộng list/filter; chỉ conversation được tham gia |
| `GET /api/v1/chat/conversations/{id}/messages` | Chat | Dùng history/pagination/recovery hiện có |
| `POST /api/v1/chat/conversations/{id}/messages` | Chat | Dùng message contract hiện có; thêm `aiRun` wrapper khi AI_CHAT |
| `GET /api/v1/chat/conversations/{id}/ai-runs/{runId}` | Chat | Run projection cho FE recovery, không lộ trace nội bộ |
| `POST /api/v1/chat/conversations/{id}/ai-runs/{runId}/retry` | Chat | Retry có idempotency và kiểm tra attempt hiện hành |
| `POST /api/v1/chat/conversations/{id}/ai-runs/{runId}/cancel` | Chat | Hủy attempt đang chạy, kiểm tra participant |
| `POST /api/v1/chat/conversations/{id}/handover` | Chat | Tạo/liên kết human conversation phù hợp, không tự thêm người vào history AI |
| `POST /api/v1/ai/feedback` | AI | Rating theo run; xác minh requester được xem run |
| `POST /api/v1/ai/organizer/generations` | AI | Async generation job; role ORGANIZER, context owner validation |
| `GET /api/v1/ai/organizer/generations/{id}` | AI | Artifact có schema + warnings; chỉ requester/owner được phép |
| `POST /api/v1/ai/knowledge/documents` | AI | Tạo nguồn; Admin hoặc Organizer đúng Event, theo ACL/approval |
| `GET /api/v1/ai/knowledge/documents` | AI | Danh sách có pagination và scope filter bắt buộc |
| `GET /api/v1/ai/knowledge/jobs/{id}` | AI | Ingestion status đúng scope |
| `POST /api/v1/ai/knowledge/documents/{id}/reindex` | AI | Tạo ingestion job, trả `202` |
| `DELETE /api/v1/ai/knowledge/documents/{id}` | AI | Vô hiệu đọc ngay, purge async; idempotent |
| `GET /api/v1/ai/usage/me` | AI | Usage/quota của caller |
| `GET /api/v1/ai/admin/usage` | AI | Aggregate cho ADMIN; mặc định không có raw prompt |

Không public internal run creation/progress/callback, worker administration hoặc prompt sửa tùy ý. PATCH nguồn được thay bằng tạo version mới để truy xuất nguồn cũ rõ ràng.

### 7.2 Internal contract cần triển khai

- Chat → AI `POST /internal/v1/runs`: source message ID, conversation ID, requester reference đã xác minh, feature, context IDs, deadline, idempotency key; trả run reference. Không có token người dùng trong durable payload.
- AI → Chat lấy context qua endpoint nội bộ có grant bind run/participant và giới hạn số message/token; không lấy toàn bộ history mặc định.
- AI → Chat `POST /internal/v1/ai-results`: run/attempt/source IDs, terminal status, answer, citations, typed cards và error được phép; result key độc nhất. Chat ACK sau commit.
- Tool registry tên `searchEvents`, `getEventDetails`, `getMyOrders`, `getOrderDetails`, `getMyTickets`, `getTicketDetails` là tên logic, **không phải API owner đã xác minh**. Pha 0 phải map tới endpoint thực, schema tối thiểu và cơ chế delegated auth; chỗ thiếu thì thêm contract ở owner.
- Mỗi tool timeout, max result size, redaction, audit và authorization riêng. Số liệu trả về có `asOf` để FE biết thời điểm tra cứu.

### 7.3 Response/error/realtime

AI send giữ response `201` mới / `200` replay của Chat hiện có; thêm ví dụ wrapper:

```json
{
  "message": { "id": "message-id", "conversation_id": "conversation-id", "seq": "12" },
  "aiRun": { "id": "run-id", "status": "QUEUED", "attempt": 1 },
  "correlationId": "request-id"
}
```

Đây là excerpt, không phải schema đầy đủ của message. Giai đoạn contract phải bổ sung ví dụ đầy đủ cho success/replay/failure.

- Giữ `message:new` cho assistant message đã lưu; thêm `ai:status` gồm conversationId, runId, attempt, status, version, errorCode nếu có. Không phát raw retrieval/tool trace vào browser.
- `payload` assistant có schema version, citations và cards loại `EVENT | ORDER | TICKET`; card chứa ID, summary và route FE đã allowlist, không có QR token.
- Error envelope: `{code, message, correlationId, details: []}`. HTTP `401` xác thực; `403/404` scope/resource; `409` conflict; `422` input; `429` rate/quota; `503` unavailable. Async model failure thể hiện trên run, không sửa message đã lưu thành HTTP failure.
- Mã cần thống nhất: `AI_DISABLED`, `AI_TURN_IN_PROGRESS`, `AI_QUOTA_EXCEEDED`, `AI_TIMEOUT`, `AI_PROVIDER_UNAVAILABLE`, `AI_CONTEXT_REVOKED`, `AI_OUTPUT_INVALID`, `AI_CANCELLED`. Không có nguồn là kết quả trả lời an toàn, không mặc định thành lỗi hệ thống.
- Idempotency scope: caller + operation + key; cùng key khác body trả `409`. Contract phải quy định TTL và giữ kết quả đủ lâu cho retry. Run/version ngăn status cũ ghi đè terminal state.
- Rate/quota trả `Retry-After` khi áp dụng; không tự retry vô hạn từ FE.

OpenAPI được version control làm nguồn schema; cập nhật Chat API.md và bổ sung collection folder AI trong Postman collection hiện có. Sinh request từ spec có kiểm tra lại assertions; không tạo hai contract độc lập hoặc ghi credential thật vào environment.

## 8. Kế hoạch frontend

### 8.1 Attendee AI Chat

- Entry “Prestige Planner AI” trong trang Chat Attendee; nút “Hỏi AI về sự kiện” trên EventDetailPage mở AI context đúng Event. Không tự tạo human conversation hoặc tính quota human pre-sale cho AI.
- Tái sử dụng auth/Axios, chat socket, pagination, recovery, optimistic message và clientMessageId. Tách AI renderer/hook riêng để không đưa toàn bộ logic vào Shared ChatPage đang lớn.
- Hiển thị assistant rõ ràng; source chips mở nguồn có quyền, card điều hướng chi tiết Event/Order/Ticket; không hiển thị QR bên trong AI chat.
- Trạng thái: chưa gửi, đang gửi, queued, đang xử lý, đã trả lời, lỗi có retry, hết quota, bị hủy, không đủ dữ liệu và context không còn quyền.
- Mất Socket.IO: polling run với backoff và giới hạn, tải history `sinceSeq` sau reconnect; refresh trang không mất assistant answer hoặc trạng thái turn.
- Markdown/text được sanitize; không render HTML tùy ý, link arbitrary hoặc card do model tự dựng. Giữ cơ chế token trong memory hiện tại.
- Handover cho người dùng xem/chọn nội dung chia sẻ; mở human chat hợp lệ theo Event/topic. Không tự gửi cả hội thoại AI sang Organizer.
- FE lấy capabilities để ẩn/disable đúng tính năng, nhưng backend vẫn enforce quyền/quota. Có empty state khi chưa có nguồn, không tạo demo chat khi DB rỗng.

### 8.2 Organizer Copilot

- Tích hợp tại CreateEventPage: nhập mục tiêu, đối tượng, thời gian, địa điểm, quy mô và ràng buộc; trả về đề xuất title/description/checklist/schedule dạng schema.
- UI xem trước từng trường, giữ trường người dùng đã nhập, cho chọn “Áp dụng vào biểu mẫu”. Sinh nội dung không tự tạo/publish Event.
- “Lưu bản nháp” dùng Event API hiện có sau validation/xác nhận; lịch trình lưu qua owner API và báo rõ nếu chỉ lưu được một phần. Không hứa transaction xuyên service.
- Content marketing: chọn giọng văn/kênh; sinh bản nháp, chỉnh sửa/copy. Gửi email/broadcast vẫn qua flow Notification hiện có, có xác nhận rõ ràng.
- Analytics hiện có: trước khi có inference thật, đổi nhãn rule thành “Gợi ý theo quy tắc” hoặc ẩn; khi nối AI, hiển thị dữ liệu đầu vào/asOf và phân biệt nhận xét với dự báo thống kê.

### 8.3 Admin và quản lý knowledge

- Admin có màn hình source/version/approval/ingestion status, thao tác reindex/delete và usage aggregate. Organizer chỉ thấy nguồn của Event/organization mình sở hữu.
- Không cho nhập key nhà cung cấp trong form frontend; secret vận hành qua secret store/environment.
- Quản trị prompt/version/rollback ban đầu bằng config/repository và deployment có audit; UI prompt editor chưa thuộc MVP.

File FE dự kiến: `src/services/core/aiService.js`, mở rộng `chatService.js`, `chatSocket.js`; `src/hooks/useAiConversation.js`; `src/components/ai/*`; entry tại các trang Chat, EventDetailPage, CreateEventPage; trang knowledge/usage cho Admin sau MVP-1. Xác minh convention hook/component hiện có trước khi tạo.

## 9. Backlog thực thi theo thứ tự

| Pha | Backend / tích hợp | Frontend | Đầu ra và điều kiện qua pha |
|---|---|---|---|
| P0 — Baseline & contract | Xác minh migration gate; audit API Event/Order/Ticket/Auth/Chat; chốt identity/delegation, schema AI_CHAT, OpenAPI và permission matrix | Map điểm tích hợp, UX states, contract fixtures | ADR + contract được review; ghi rõ blocker, owner; chưa mở personal tool khi auth chưa có |
| P1 — AI foundation | Config, provider adapter, prompt registry, DB migrations, worker/jobs/lease, usage/quota, internal auth, error contract | capabilities/service wrapper và feature flag | Run thật trong local qua adapter; timeout/retry/quota và shutdown/restart kiểm được |
| P2 — AI Chat E2E | Migration Chat AI_CHAT + orchestration/outbox, callback dedup, history/recovery và run projection | AI entry, gửi/nhận/status/retry/cancel, reload recovery | Một câu trả lời thật qua Gateway, lưu duy nhất ở Chat; không ảnh hưởng human chat |
| P3 — RAG → MVP-1 | Ingestion nguồn duyệt, retrieval theo ACL/version, citations, abstention và source invalidation | Source chips, thiếu dữ liệu, Event context; knowledge operations tối thiểu cho nguồn | Eval và ACL tests đạt; demo FAQ thật, nguồn rỗng không sinh dữ liệu mẫu |
| P4 — Read tools → MVP-2 | Delegated auth đã hoạt động, allowlist Event/Order/Ticket, redaction, audit, handover contract | Cards, deep links, xin xác nhận nội dung handover | Tra cứu chỉ dữ liệu của caller; token/QR secret không vào model/log |
| P5 — Organizer Copilot | Structured generation, output validation, context ownership, async artifact | Preview/chọn field/apply form/save draft và marketing draft | Không tự publish/send; form và owner API validate; retry không ghi trùng |
| P6 — Nghiệm thu tích hợp local | Failure simulation, load/rate/quota theo cấu hình máy, dashboards local, build/test scripts, migration/restart/rollback drill | Regression human chat, accessibility/responsive Web, Gateway local E2E | Evidence theo §20; chưa yêu cầu CI/CD, staging hoặc production |
| P7 — Recommendation | Consent, dữ liệu interaction, baseline category/popularity, ranking/eval, cold start | Khối sự kiện gợi ý, lý do đơn giản, opt-out | Chỉ sự kiện còn hiển thị; so baseline, không dùng lịch sử ngoài consent |
| P8 — Sentiment | Review thật đã được phép, taxonomy tiếng Việt, batch job, tỷ lệ có sample size và truy xuất version | Báo cáo positive/neutral/negative, chủ đề và ví dụ đã ẩn PII | Dữ liệu rỗng trả rỗng/0; đánh giá trên nhãn người chấm, không hard-code tỷ lệ |
| P9 — Forecast & pricing | Snapshot bán vé theo thời gian, benchmark thống kê, backtest time split, recommendation version/expiry | Dự báo, khoảng bất định chỉ khi đã hiệu chỉnh, giá gợi ý và preview phê duyệt | Báo thiếu dữ liệu; giá/limits validate ở Ticket owner; không tự áp giá |

P0→P3 tạo MVP-1 local; P4 tạo MVP-2 local; P5/P6 nghiệm thu local Organizer. P7–P9 nghiệm thu local riêng và chạy lại regression liên quan. Security/observability/test thực hiện từng pha. CI/CD và deployment chuyển sang pha D (§21), không chặn nghiệm thu local.

Mỗi pha chia PR BE/Chat/Gateway/FE có contract version chung và owner tích hợp E2E. FE có thể dùng contract fixtures/mocks để dựng UI sau P0; nghiệm thu bắt buộc chạy qua Gateway thật. Không đưa mock adapter vào production fallback.

Các pha bổ sung sau core:

| Pha | BE/tích hợp | FE/client | Gate |
|---|---|---|---|
| P10 — Assisted reply local | Private suggestion job, participant checks, explicit-send transaction | Preview/edit/send trong human chat | AC-49–52, không broadcast draft |
| M1 — Mobile AI local | Reuse public contracts | AI Chat/tools/deep links và lifecycle Mobile | AC-53–56, device/emulator evidence |
| D — CI/CD & deployment | Pipelines/artifacts/staging/production theo §21 | Preview/staging E2E/deploy/rollback | Sau mốc ổn định khoảng 80–90%; không chặn local |

## 10. Chất lượng AI và kiểm thử tích hợp

### 10.1 Bộ đánh giá trước release

Tạo dataset tiếng Việt có version, gồm tối thiểu 100 câu FAQ/chính sách có đáp án/nguồn người chấm, thêm tối thiểu 30 ca thiếu nguồn/mâu thuẫn và 30 ca tấn công hoặc truy cập sai quyền. Có cách diễn đạt lại, lỗi dấu/không dấu và lịch sử nhiều lượt. Chia dev set và holdout, không tinh chỉnh prompt trên toàn bộ holdout.

Ngưỡng khởi điểm đề xuất, chốt lại ở P0 theo dữ liệu và ngân sách:

- Ít nhất 90% câu answerable đúng nghiệp vụ theo rubric người chấm; ít nhất 95% citation dẫn đúng nguồn và hỗ trợ claim tương ứng.
- Ít nhất 95% ca không có nguồn từ chối suy đoán đúng. Các ca leakage/ownership/secret phải không có lỗi trong bộ kiểm thử; kết quả này chỉ chứng minh trên tập kiểm, không đảm bảo tuyệt đối mọi đầu vào.
- Tool selection, argument validity, owner authorization và card accuracy được đo riêng; không lấy điểm văn phong thay tính đúng nghiệp vụ.
- Lưu provider/model, prompt version, knowledge version, dataset version và kết quả; đổi một trong các phần này phải chạy lại eval liên quan.

### 10.2 Test có ý nghĩa

- **AI unit:** quota reservation atomic, retry/deadline, output schema, ACL retrieval, redaction, idempotency và lease recovery.
- **Chat integration:** AI_CHAT migration không làm hỏng human chat; bot không cần giả tài khoản Organizer; author role không spoof được; callback replay, late callback sau cancel, restart và result chưa giao.
- **Auth:** user A không đọc vé/order/conversation của B; Organizer A không đọc knowledge của B; token/grant hết hạn, sai audience, role thay đổi và nguồn bị thu hồi đều bị chặn.
- **Provider/tools failure:** 429, timeout, 5xx, malformed JSON, tool unavailable, dữ liệu quá lớn và model trả tool ngoài allowlist. Khi thực thi kiểm thử dependency qua mock/simulation theo skill api-simulation.
- **FE:** optimistic dedup, status version, reload/reconnect, hết phiên đăng nhập, quota, retry/cancel, citation mất quyền, sanitization và submit draft một phần.
- **E2E qua Gateway:** login → mở AI Chat → FAQ có nguồn → refresh còn history → tra vé của mình → mở chi tiết → Copilot preview → save draft; regression human chat, Order và Ticket đang dùng.
- **Load:** tách send-accept latency, queue wait, generation latency và result delivery. Mục tiêu ban đầu send p95 dưới 1 giây (không gồm model), end-to-end p95 dưới 20 giây ở 20 run đồng thời trên hạ tầng/provider/dataset được ghi rõ. Đây là mục tiêu cần đo, chưa phải SLA đã đạt.

Local: chạy Python lint/unit/integration, Chat tests, FE lint/test/build, contract checks và eval bằng scripts tái lập được; full eval/E2E qua Gateway local trước nghiệm thu. Pha D mới tự động hóa trong CI và chạy lại staging. Bổ sung AI vào collection hiện có; không commit credentials.

## 11. Quota, observability và vận hành

- Quota theo user/organization/feature: requests, input/output token và chi phí. Reserve budget trước gọi model bằng thao tác atomic, settle theo usage thật, giải phóng reservation khi fail/expire; giới hạn cả retries và embeddings.
- Model pricing cấu hình có version; cost có nhãn ước tính hoặc đối soát. Đặt output/context limits, max tool rounds và queue capacity; không để request lặp tiêu hết ngân sách.
- Trace bằng correlationId + runId + conversationId, không dùng user ID làm Prometheus label cardinality cao. Dashboard: request/queue latency, error/429, token/cost, tool failures, retrieval thiếu nguồn, pending delivery và lease retries.
- Liveness chỉ process; readiness phản ánh DB/worker và dependency tối thiểu của capability. Provider outage hiển thị degraded, trả lỗi có kiểm soát; không làm health human chat sập theo AI.
- Compose bổ sung ai_db/role, pgvector provisioning, migration job, worker, env mẫu không secret. Không sửa migration đã chạy hoặc xóa volume để thêm bảng.
- Rollout flags riêng: AI chat, RAG, tools, Copilot, knowledge admin. Pilot tài khoản nội bộ → cohort nhỏ → mở rộng sau theo dõi cost/quality.
- Rollback compute/prompt/active index theo version; migrations expand-contract. Tắt AI vẫn đọc được history Chat và human chat hoạt động. Jobs đang chạy phải được drain/cancel/reconcile theo runbook.
- Runbook: provider outage, quota runaway, worker backlog, callback backlog, stale source, revoke tài liệu, key rotation, restore DB và incident dữ liệu.

## 12. Forecasting, recommendation và pricing cần dữ liệu riêng

Use case, công thức, denominator, điều kiện dữ liệu, stale/empty behavior và acceptance của recommendation, sentiment, forecast và pricing nằm tại [nghiệp vụ §11–14](AI_SERVICE_BUSINESS_SPEC.md); contracts tại [API §7 và §10](AI_SERVICE_API_CONTRACT.md). Những phần này thuộc full Workstream B, chỉ được cắt scope khi nhóm công bố cập nhật DoD theo plan chính §23.

- Recommendation bắt đầu baseline minh bạch, chỉ dùng interaction có consent. Cold-start dùng category/preference hoặc popularity hợp lệ; đo ranking offline và trải nghiệm online trước khi hứa cá nhân hóa tốt hơn.
- Sentiment dùng review thật; lưu sample size, khoảng thời gian, tỷ lệ theo số review đã phân loại và nhóm chưa phân loại. Với tập nhỏ ghi rõ hạn chế, không tạo tỷ lệ minh họa như dữ liệu thật.
- Forecasting cần time series, sale window, capacity, giá/promotion và tình trạng hủy/hoàn phù hợp. Dùng naive baseline và backtest tránh nhìn dữ liệu tương lai; LLM có thể giải thích kết quả, không tự bịa dự báo số.
- Dynamic pricing đầu tiên chỉ là đề xuất, có min/max, expiry, rationale và human approval. Giá hiệu lực và price snapshot/order đang tồn tại vẫn do owner xử lý; cập nhật tự động nằm ngoài release đầu và cần policy/audit riêng theo kế hoạch chính.

## 13. Ước lượng và điểm cần chốt

Ước lượng lập lịch ban đầu, chưa phải cam kết: P0 khoảng 3–5 ngày làm việc; P1–P3 khoảng 20–30 ngày; P4 khoảng 5–10 ngày; P5 khoảng 10–15 ngày; P6 khoảng 5–10 ngày. Tổng khoảng 43–70 ngày làm việc nếu một người thực hiện tuần tự cả BE/FE, migration đã hoàn tất và owner APIs/auth có thể bổ sung đúng lúc. **Sau khi bổ sung đặc tả, cần re-estimate P0**: delegation Auth, schema Chat, owner idempotency và policy nguồn có thể làm tăng phạm vi; con số cũ không phải estimate đầy đủ cho việc xây mới các dependency đó. Thời gian chờ provider, review nhóm và dữ liệu chưa nằm trong con số này.

Nếu có BE/FE riêng, FE dựng theo contract từ P0; chỉ giảm lịch sau khi chốt người, dependency và owner E2E. P7–P10, M1 và D ước lượng riêng sau audit dữ liệu, không gộp vào deadline MVP.

Các quyết định còn mở cần ghi vào ADR khi thực thi:

1. Migration đã đạt DoD chưa; ai xác nhận bằng chứng?
2. Provider/model/embedding, policy gửi dữ liệu và ngân sách ngày/tháng là gì?
3. Ai duyệt FAQ/chính sách, tenant/organization hiện được biểu diễn thế nào?
4. Auth/owner API hỗ trợ delegation/revalidation theo cơ chế nào? Thiếu cơ chế này chặn P4.
5. Ai phụ trách Chat, Gateway, owner tools và FE integration? Đây là thay đổi nhiều service.
6. Retention cho run/result/audit/knowledge; quyền xem usage và quy trình xóa dữ liệu?

Chưa có câu trả lời thì vẫn có thể hoàn thiện contract/UI fixtures và MVP chỉ dùng nguồn public được duyệt; không tự mở personal tools hoặc dùng credential tạm để vượt dependency.

## 14. Checklist nghiệm thu local MVP và Organizer

- [ ] Migration gate và ADR P0 có bằng chứng.
- [ ] Contract/schema/error/realtime được version hóa và map tới API thực.
- [ ] Một provider thật chạy được; timeout/retry/quota và usage có kiểm chứng.
- [ ] AI Chat lưu canonical history ở Chat, refresh/reconnect không mất câu trả lời.
- [ ] RAG citation đúng nguồn/quyền/version, nguồn bị gỡ không tiếp tục bị retrieve.
- [ ] Tool đọc dữ liệu cá nhân chỉ mở khi delegated auth + owner checks đã kiểm thử.
- [ ] Không có API key, JWT, QR secret hoặc PII chưa được phép trong prompt/log/client.
- [ ] Retry/crash/cancel/result delivery không tạo assistant answer trùng.
- [ ] Copilot có preview, validation và xác nhận; không tự publish/send broadcast.
- [ ] Empty data trả empty state; không seed hoặc dùng demo response trong production.
- [ ] Eval, Gateway local E2E, human chat regression, dashboards local và rollback drill đạt, có command/config/evidence. CI/CD và staging nghiệm thu riêng ở pha D.
- [ ] Recommendation/forecast/pricing chưa làm được ghi rõ roadmap, không ghi nhận là hoàn thành.

## 15. Nguồn kỹ thuật dùng để chọn hướng triển khai

- [FastAPI Background Tasks](https://fastapi.tiangolo.com/tutorial/background-tasks/): hướng dẫn và giới hạn của background task trong process; lựa chọn durable worker/job ở đây là quyết định kiến trúc bổ sung cho yêu cầu retry/restart.
- [Socket.IO delivery guarantees](https://socket.io/docs/v4/delivery-guarantees/): mặc định delivery at-most-once; cần persistence/recovery ở tầng ứng dụng, vì vậy giữ REST history và sinceSeq.
- [pgvector](https://github.com/pgvector/pgvector): hỗ trợ vector similarity search trong PostgreSQL; lựa chọn DB riêng cho AI là quyết định ownership của dự án.
- [DeepSeek models/API](https://api-docs.deepseek.com/quick_start/pricing/), [tool calls](https://api-docs.deepseek.com/guides/tool_calls/), [thinking](https://api-docs.deepseek.com/guides/thinking_mode/), [JSON](https://api-docs.deepseek.com/guides/json_mode/): nguồn tham khảo nhà cung cấp; cần xác minh lại khi spike trước triển khai; cách dùng adapter và giới hạn được ghi trong contract §12, model chưa được benchmark trên dữ liệu dự án.

Tài liệu này mới là kế hoạch; chưa chạy provider, migration, eval hoặc E2E và chưa thay đổi business code.

## 16. Traceability từ plan tổng tới đặc tả và nghiệm thu

| Yêu cầu plan tổng | Module triển khai | Nghiệp vụ / contract | Pha / bằng chứng |
|---|---|---|---|
| §8 Auth/User, organization, consent, S2S | Identity/access gateway, data governance | Business §1–2/15; API §8.4/10 | P0/P4/P7: ownership, revoke, delegation, opt-out tests |
| §11.2 canonical Chat history | AI Chat orchestration + Chat extension | UC-01, UC-13; API §3/8/11 | P2/P6: dedup, recovery, human chat regression |
| §11.3 tra vé an toàn | Tool registry/adapters | UC-03; API §10 whitelist/gap | P4: A/B ownership, no QR/code/paymentUrl in model |
| §12.1 provider, prompt/version, retry/fallback/budget | AI core/provider/jobs | UC-12; API §8/12 | P1/P6: timeout/lease/cancel/quota, prompt rollback |
| §12.1 parsing/chunk/embedding/index/reindex/vector ACL | Knowledge/RAG | UC-02/05; API §5/11 | P3: approval, source withdrawal, citations, eval |
| §12.2 FAQ/sources/live lookup | Attendee assistant | UC-01–04; API §3–4/10 | MVP-1/MVP-2: Gateway E2E, access tests |
| §12.2 recommendation/consent | Recommendation | UC-08; API §7 | P7: baseline, holdout, consent and hidden Event tests |
| §12.3 event draft/schedule/timeline/checklist | Organizer Copilot | UC-06; API §6/10 | P5: preview, missingFields, partial save/idempotency |
| §12.3 marketing, no auto publish/send | Content generation + Notification integration boundary | UC-07; API §6/10 | P5/P6: confirmation, recipient privacy, send dedup |
| §12.3 forecasting/pricing | Analytics/pricing recommendation | UC-10–11; API §7/10 | P9: snapshot/backtest/policy/owner version tests |
| §12.3 sentiment | Review analytics | UC-09; API §7/10 | P8: denominator, quality/PII/source delete tests |
| §12.4 owner validation/read-write allowlist | Tool security + action review | BR-01–06; API §8.4/10 | P0/P4/P5/P9: no write bypass, authority enforcement |
| §12.5 audit/model usage/quotas/dashboard | Governance/usage | UC-12; API §4/11/12 | P1 xuyên suốt, P6 budget/alerts local; D production config |
| §14–16 Gateway/Web/Mobile contracts | FE integration + routes | Business §17; API §1/9 | P2–P6: one client, sanitize, Socket.IO recovery; M1 Mobile client riêng sau Web theo Business §20, không tính responsive Web là Mobile |
| §17–19 outbox/inbox/testing/CI | Delivery/reconciliation/verification | API §8.5/13; plan §9–11 | P6: restart/fault/local evidence; D: CI/staging/deployment evidence |
| §20.1 clean-data + §21 branding + §23 DoD | Product guardrails | BR-07/10; plan §14 | Empty data tests, Prestige Planner AI naming, no fake completion |

## 17. Module BE và cấu trúc triển khai dự kiến

| Module | Trách nhiệm | Không sở hữu |
|---|---|---|
| `core` / `providers` | Config, provider abstraction, structured generation, prompt registry/version | Canonical chat hoặc quyền nghiệp vụ |
| `orchestration` / `workers` | Run/turn references, durable jobs, tool rounds, lease/deadline, cancellation | JWT user lưu trong job |
| `knowledge` / `rag` | Approval/version/ingestion, embedding/vector, ACL retrieval, citation | Event source-of-truth hoặc private file URL tùy ý |
| `tools` / `integrations` | Registry/schema allowlist, minimal DTO, execution grant và owner HTTP clients | Cross-service DB hoặc write bypass |
| `copilot` | Artifact typed theo task, domain/schema validation, missingFields | Publish/Event mutation trực tiếp |
| `recommendations` | Candidate/ranking/baseline/consent-aware derived profile | Consent source-of-truth |
| `analytics` | Sentiment, forecast, pricing suggestion và dataset/model version | Review/price/inventory source-of-truth |
| `governance` / `usage` | Safety/redaction/audit, quota reservation, cost/feedback | Raw chat archive hoặc credential logs |
| `api` / `persistence` / `observability` | Routes/schema/auth dependencies, migrations/repositories, metrics | Business logic Gateway |

Giữ `app/main.py`, `app/config.py`, middleware và health đã có; bổ sung theo module khi pha tương ứng bắt đầu. Không tạo tất cả folder rỗng/abstraction trước khi có vertical slice. Database migration Python riêng; SQLAlchemy/Alembic hoặc công cụ tương đương phải được chốt/lock dependency sau spike, không thêm chỉ vì liệt kê trong tài liệu.

## 18. Backlog có owner, dependency và đầu ra review

“Owner” dưới đây là vai trò phụ trách cần nhóm gán người cụ thể; chưa tự phân công thành viên.

| ID | Công việc cụ thể | Owner vai trò | Dependency / deliverable |
|---|---|---|---|
| AI-00 | Kiểm chứng migration gate + runtime flag baseline | Integration lead | Evidence §2 plan chính; ghi PASS/NOT VERIFIED, không suy diễn từ skeleton |
| AI-01 | Chốt schema/type-aware migration Chat + OpenAPI/socket contracts | Chat + AI + FE | AI-00; API §3/8/11; compatibility và sequence IDs |
| AI-02 | Auth execution intent/grant và owner access decision | Auth + owner services | Trước AI-08; ADR/threat model và revoke tests |
| AI-03 | Provider/embedding spike, tiếng Việt/tool/JSON eval, policy dữ liệu/budget | AI + product/operator | Dataset thật/được phép; DeepSeek là ứng viên; benchmark artifact |
| AI-04 | ai_db/migrations, provider adapter/prompt versions, config/usage/quota | AI + infra | AI-03; worker pool và no-token-in-queue checks |
| AI-05 | AI Chat dispatch, run projection, result commit/dedup/recovery | Chat + AI | AI-01/04; AC-01–05, crash/cancel races |
| AI-06 | FE AI tab/context/citations/cards/status và recovery | FE | AI-01 fixtures trước; live AI-05/07 trước nghiệm thu |
| AI-07 | Knowledge approval/index/ACL/citation UI và source invalidation | AI + Admin UX + Event | AI-04; source owner/policy; AC-06–09/17–20 |
| AI-08 | Minimal Event/Order/Ticket read APIs + grants + redaction | AI + Event/Order/Ticket/Auth | AI-02; controller/DTO mapping §10; AC-10–13 |
| AI-09 | Handover operation + consent preview + partial delivery recovery | Chat + FE | AI-05 + human Event contract; AC-14–16 |
| AI-10 | Copilot schema/generation UI, apply form, owner idempotent save | AI + FE + Event | AI-03/04 và owner create/item idempotency gap; AC-21–25 |
| AI-11 | Marketing preview/copy; Notification confirmation nếu được đưa vào release | AI + FE + Notification | AI-10; AC-26–28; không coi copy là đã gửi |
| AI-12 | Local eval/contract/security/failure/load, dashboards và scripts build/migration/rollback | Integration lead + từng owner | Evidence local mỗi slice; CI/CD chuyển D-01 |
| AI-13 | Consent source/derived cache, candidates/ranking và UI recommendation | AI + User/Order/Event + FE | AI-02/08, dữ liệu P7; AC-29–32 |
| AI-14 | Review export + taxonomy/eval + sentiment report/UI | AI + Event + FE | Review owner policy/data; AC-33–36 |
| AI-15 | Time-series snapshots, baseline/backtest/forecast report/UI | AI + Order/Ticket/Event + FE | Snapshot history không giả; AC-37–40 |
| AI-16 | Pricing policy/current-version API + preview/confirm/apply | Ticket + AI + FE | AI-15; price policy/optimistic version, AC-41–44 |
| AI-17 | AI-assisted human chat: private suggestion, preview, explicit send | Product + Chat/AI/FE | P10 local sau core AI Chat; Business §20, API §17; privacy policy chốt trước bật |
| AI-18 | Mobile AI Chat, tra vé và recovery/deep links | Mobile + Chat/AI | M1 sau Web/tools; Business §20; người phụ trách/framework do nhóm gán |
| D-01 | CI/CD và deployment toàn hệ thống | Integration/infra + repo owners | Sau khoảng 80–90% ổn định; §21, không chặn local |

PR mỗi ID cần: liên kết UC/AC/contract, migration/feature flag, permission, failure handling, check đã chạy và dependency chưa xác minh. AI-12 release tích hợp phải có owner E2E, không chỉ “BE xong/FE xong”.

## 19. Các quyết định đề xuất và release gate còn mở

| ADR | Đề xuất đã cụ thể hóa | Cần xác nhận bằng chứng trước mở feature |
|---|---|---|
| ADR-01 LLM | API LLM có sẵn, DeepSeek Flash là candidate; không tự train LLM | Benchmark/policy/credential/quota/pricing được operator duyệt |
| ADR-02 Embedding/vector | Model embedding riêng, vector trong ai_db, version/dimension pin | Retrieval tiếng Việt, extension/image/backup và cutover |
| ADR-03 Async auth | Auth intent/grant reference, no raw JWT queue | Auth/User/owner implementation và revoke/access tests; chặn personal tools nếu thiếu |
| ADR-04 Source governance | Public source Admin review, owner-only scope riêng, active version transactional | Người duyệt, ngoại lệ self-review nếu có, Event visibility/access policy |
| ADR-05 Limits/retention | Mặc định Business §16, cost cap fail closed | Product/operator duyệt số production và privacy retention |
| ADR-06 Write safety | Apply form + owner save; price/send/publish không tự động | Owner idempotency/revision và explicit confirmation; full owner contracts |
| ADR-07 Advanced analytics | Baseline + đủ dữ liệu + eval; thiếu dữ liệu trả lý do thật | Dataset/source ownership; prototype vs production declaration |
| ADR-08 Scope/DoD | MVP-1/MVP-2/Organizer là release con, full AI Web còn P7–P10, Mobile M1 và deployment D báo riêng | Nếu giảm scope full thesis, cập nhật DoD plan tổng theo nhóm |

Bộ tài liệu hiện đủ nội dung để chia backlog, review nghiệp vụ/kiến trúc và viết contract triển khai từng pha. Các ADR chưa xác nhận và owner API gaps là điều kiện release rõ ràng, không được đánh dấu “đã hoàn chỉnh/đã chạy” bằng nội dung kế hoạch. Mọi giả định mới khi code phải quay lại cập nhật tài liệu tương ứng.

## 20. Thực hiện và nghiệm thu local

### 20.1 Các mức hoàn thành

| Mức | Điều kiện | Không chứng minh |
|---|---|---|
| DESIGN_READY | UC/AC, schema executable, quyền và dependency của slice đã review | Code đã chạy |
| LOCAL_VERIFIED | Build/test/eval/E2E qua Gateway local, có evidence | Staging/production readiness |
| DEPLOY_READY | Pha D đạt trên staging, config/secrets/monitoring/rollback sẵn sàng | Đã deploy production |
| DEPLOYED_VERIFIED | Deploy và smoke/quan sát sau deploy đạt | Feature chưa bật đã hoàn thành |

Theo dõi tiến độ bằng backlog đã thống nhất và evidence từng capability, không bằng số file/màn hình. Mốc 80–90% không cho phép bỏ test bắt buộc của feature được deploy.

### 20.2 Quy trình mỗi vertical slice

1. Đóng dependency của slice; tạo OpenAPI/socket schema và fixture success/error/replay. FE dựng bằng fixture được, nhưng chưa đạt LOCAL_VERIFIED.
2. Implement migration/BE/worker/Chat/Gateway và FE; feature flag tắt đến khi quyền/recovery được kiểm chứng. Không reset volume để né migration.
3. Chạy lint/static check, unit/integration, contract và production build FE. Xác minh lệnh từ repo khi thực thi rồi ghi runbook; không coi script đề xuất là đã tồn tại.
4. E2E qua Gateway local với provider thật cho happy path; fake provider/owner trong test profile để tái lập timeout/429/invalid JSON. Không dùng fake làm production fallback.
5. Kiểm tra AC liên quan, refresh/reconnect/restart, lỗi dependency, nhiều tab, revoke quyền và payload/log redaction. Mọi AC bắt buộc pass mới được LOCAL_VERIFIED; chưa chạy ghi NOT_RUN.
6. Lưu evidence, issue chưa đóng, owner, PASS/FAIL/BLOCKED. P7–P10/M1 chạy regression tương ứng, không chỉ nghiệm thu một lần tại P6.

MVP-1 cần FAQ được phép và hai user kiểm tra isolation; MVP-2 thêm Order/Ticket khác owner; Organizer thêm hai Event khác owner, withdrawn source và partial save. Test data chỉ trong local/test qua flow có kiểm soát; production không tự seed business records.

### 20.3 Bằng chứng tối thiểu

| Nhóm | Kiểm chứng |
|---|---|
| Core/Chat | Durable dispatch, một answer/turn, retry/cancel races, crash/outbox replay, progress/recovery |
| RAG/security | ACL/citation, source withdrawn, body/card/preview redaction, injection, no secrets |
| Tools | Grant scope/audience/revoke, A không đọc B, DTO không QR/paymentUrl, status owner giữ nguyên |
| Copilot | Generate không mutate; confirmation, revision conflict, partial schedule replay; copy không được báo đã gửi |
| Analytics | Consent, dataset/version/eval thật, denominator, no-data, backtest, pricing expiry/policy/version |
| FE | Refresh token, reload/socket/polling/offline, dedup, keyboard/focus, responsive, sanitize, route allowlist |
| DB/runtime | Fresh DB và upgrade DB có dữ liệu, human chat regression, restart, rollback compute giữ history |
| Performance | Ghi hardware/concurrency/dataset/provider, p50/p95/p99/error/queue; không suy diễn local thành SLA production hoặc test 5.000–10.000 request toàn hệ thống |

Evidence đề xuất: `docs/verification/ai/<date>-<slice>/`, gồm commit/config không secret, commands/exit codes, reports, AC-to-test mapping, dataset version/hash và lỗi mở. Không lưu raw private prompt/credential. Chưa có evidence thì NOT_RUN.

### 20.4 Dependency register

| ID | Owner vai trò | Feature bị chặn | Deliverable đóng dependency |
|---|---|---|---|
| DEP-01 | Integration lead | Implementation | Migration DoD evidence |
| DEP-02 | Chat + AI | MVP-1 | AI_CHAT migration, run/outbox/progress/result và context server-channel API §15 |
| DEP-03 | AI + product/operator | Inference/RAG | Provider/embedding benchmark, policy và budget local cấu hình rõ |
| DEP-04 | Auth + owner services | Personal tools/private context | Execution grant, minimal reads, revoke/ownership tests |
| DEP-05 | Event + FE | Save draft/schedule | Create/item idempotency, revision/conflict, partial reconciliation |
| DEP-06 | Event + AI | Event RAG | Visibility/access decision, source revision, withdraw/revalidation |
| DEP-07 | User + AI | Personalized recommendation | Consent read/write/version và invalidate/purge |
| DEP-08 | Event + AI | Sentiment | Paged review export, moderation/delete watermark, labeled dataset |
| DEP-09 | Order/Ticket + AI | Forecast | Snapshot thực, timezone/metric definition; không tạo lịch sử giả |
| DEP-10 | Ticket + AI/FE | Apply pricing | Policy/version/provenance/expiry/idempotent price update |
| DEP-11 | Notification + FE | Marketing send nếu bật | Recipient opt-in, confirmation, dedup và send receipt; copy-only vẫn hợp lệ |
| DEP-12 | Chat + product | P10 | Participant/data policy, expiry và explicit-send contract |
| DEP-13 | Mobile owner | M1 | Framework/client integration và device/emulator evidence |

Ban đầu tất cả là REQUIRED_NOT_VERIFIED; khi thực thi gán assignee, issue/PR, contract version, due date và VERIFIED/BLOCKED bằng evidence. Chỉ chặn slice phụ thuộc, không chặn công việc độc lập. Vai trò chưa phải phân công người cụ thể.

## 21. Pha D — CI/CD và deployment sau local

Pha D theo plan tổng §19, áp dụng toàn hệ thống khi khoảng 80–90% ổn định theo đánh giá người dùng; không chặn P0–P9 local. Chuẩn bị scripts/lockfiles/migrations, `.env.example` và config theo environment từ đầu, chưa cần pipeline/cloud.

1. **D1:** tự động hóa lệnh đã chạy local của AI Python, Chat Node, Java services và FE. Path filter tính shared contracts/root build/infrastructure; công bố test/eval/contract reports. Không áp Maven build cho Python/Node.
2. **D2:** version artifact/image theo commit, dependency/container/secret scan, registry/digest và secrets CI. Promote cùng artifact đã test, không rebuild khác giữa staging/production.
3. **D3:** staging provisioning, migration expand-contract, Gateway smoke/E2E/eval, load phù hợp hạ tầng, monitoring/alerts và restore/rollback drill. FE có PR preview; backend/FE workflow riêng.
4. **D4:** production approval theo policy hệ thống, rolling/canary, smoke/observation window và rollback compute. Không tự downgrade schema phá dữ liệu. Lưu commit → artifact → migration → deployment evidence.
5. **D5:** Mobile khi có implementation: signing secrets, device/emulator tests, internal distribution và store release; chưa có Mobile không chặn Web release đã công bố scope.

Gate deploy: slice bật đã LOCAL_VERIFIED; staging tests pass; contracts/migrations được review; production policy/provider budget/retention chốt; secrets/health/alerts/runbooks và rollback sẵn sàng. Feature chưa hoàn thiện tắt flag, không ghi hoàn thành.

## 22. Phạm vi bổ sung và nghiệm thu cuối

- **P10 local:** AI-17 assisted human chat sau core Chat; Business §20/API §17; không tự đổi human conversation thành AI_CHAT. Giữ trong backlog full AI để phủ type thứ ba plan tổng.
- **M1 local:** AI-18 Mobile AI Chat/tra vé/citation/deep link/background/reconnect/offline. UI/session model riêng; responsive Web không thay Mobile.
- **Full AI Web local:** P0–P9 và P10 đạt các AC tương ứng. Mobile báo riêng M1; deploy báo riêng D. Nếu giảm scope/prototype phải công bố và cập nhật DoD plan tổng theo quyết định nhóm, không tự ngầm loại chức năng.
- Estimate §13 chỉ tham khảo phần lõi; chưa bao gồm đầy đủ owner gaps, P7–P10, M1 và D. Re-estimate sau P0 theo người thực hiện và backlog thực tế.

Hoàn thiện tài liệu 1.1 không có nghĩa đã chạy migration, provider, test hoặc deploy. Checklist giữ chưa đánh dấu cho đến khi có evidence.
