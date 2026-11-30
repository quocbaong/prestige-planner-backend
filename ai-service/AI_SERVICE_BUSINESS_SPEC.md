# Đặc tả nghiệp vụ AI Service và trải nghiệm Web — Prestige Planner

> **Quyết định P0, 11/11/2026:** Provider inference là DeepSeek, model cấu hình ban đầu `deepseek-flash`; embedding chưa chốt. Khả năng truy cập API, benchmark tiếng Việt, tool calling, JSON, latency và usage accounting đều NOT_VERIFIED; chưa đánh dấu production-ready. Local không áp trần tổng chi phí phát triển/test, nhưng vẫn xây usage/cost tracking và budget cấu hình được, cùng timeout, token/retry limits và concurrency. Sử dụng cùng logic cho local và production. Quyết định này thay các mô tả trước đó coi provider/model hoàn toàn chưa chọn.


Phiên bản thiết kế: 1.1, cập nhật 10/11/2026. Tài liệu con bắt buộc của [kế hoạch triển khai](AI_SERVICE_FE_IMPLEMENTATION_PLAN.md). Ưu tiên hoàn thiện và kiểm thử local; CI/CD/deployment là pha sau khi hệ thống khoảng 80–90% ổn định. Nguồn phạm vi: `prestige-planner-workstream-b-development-plan.md` §8–19, §20.1, §22–23.

“Phải” mô tả hành vi đích cần nghiệm thu, không khẳng định code đã có. Các giới hạn số, ngưỡng dữ liệu và retention trong tài liệu là **mặc định thiết kế đề xuất**, cấu hình được và phải được owner sản phẩm/vận hành duyệt trước production. Không tự sửa nghiệp vụ của service owner để làm AI hoạt động.

## 1. Vai trò, phạm vi và nguyên tắc

| Actor | Phạm vi chức năng | Giới hạn |
|---|---|---|
| Attendee đã xác thực | AI Chat, FAQ/RAG, tra Event/Order/Ticket của mình, recommendation, feedback, handover | Không đọc người khác, thao tác tài chính hoặc check-in qua AI |
| Organizer đã xác thực | AI Chat theo phạm vi của mình, Copilot, nguồn Event sở hữu, sentiment/forecast/pricing sự kiện sở hữu | Không đọc hội thoại AI của Attendee hoặc Event của Organizer khác |
| Vendor | Human chat giữ nguyên | Không mở AI Chat/Copilot Vendor chỉ vì UI có mục AI; UC-13 hỗ trợ reply trong human chat chỉ khi participant/policy cho phép |
| Admin | Nguồn nền tảng, moderation/approval, aggregate usage và audit theo nhiệm vụ | Không mặc định có quyền đọc đơn/vé hoặc raw private AI history |
| AI worker/service principal | Xử lý run đã được phép, gọi tool trong execution grant | Không có quyền toàn bộ dữ liệu; không trở thành người dùng giả |
| Guest/chưa xác thực | Không có AI Chat trong release đầu | FE hướng dẫn đăng nhập, không tạo history tạm trên server |

Quy tắc chung BR-01–BR-10:

1. **BR-01 Ownership:** JWT hợp lệ chưa đủ; owner kiểm tra resource, role, membership hiện tại và organization. Dùng owner-user ID khi organization chưa có; không nhận tenant tùy ý từ client.
2. **BR-02 Source of truth:** AI không xác nhận đã trả tiền, phát vé, hoàn tiền, còn chỗ, giữ chỗ hoặc đổi giá nếu không có kết quả owner hợp lệ. Không đổi tên status nguồn thành status khác vì suy diễn.
3. **BR-03 No implicit action:** “Tôi muốn hoàn tiền/đặt vé/gửi email” không tự thực thi write tool. Trả hướng dẫn hoặc liên kết flow owner; confirmation phải chỉ rõ thao tác, resource và nội dung.
4. **BR-04 Scope:** context Event cố định theo conversation. Đổi Event tạo conversation mới; không mang knowledge riêng của Event A sang B.
5. **BR-05 Missing information:** hỏi lại khi thiếu Event/đơn/vé, phân biệt câu hỏi chung với câu hỏi cá nhân. Không đoán mã tài nguyên hoặc danh tính người dùng.
6. **BR-06 Data minimization:** model chỉ nhận trường nằm trong allowlist, không có QR/ticketCode dùng check-in, URL thanh toán riêng, invitation token, credentials hoặc notes chứa PII tự do.
7. **BR-07 Transparency:** hiển thị Prestige Planner AI, nguồn, thời điểm số liệu và trạng thái thiếu dữ liệu. Không dùng score nội bộ như xác suất câu trả lời đúng.
8. **BR-08 Human chat compatibility:** quota pre-sale, contact masking, Vendor SLA, stage human và event reply ordering không tự động áp sang AI_CHAT; các rule đó vẫn giữ nguyên ở HUMAN_CHAT.
9. **BR-09 Provider data:** chỉ gửi nội dung cần thiết cho provider đã duyệt; consent cho cá nhân hóa tách khỏi cơ sở xử lý câu hỏi cá nhân. Policy/consent chưa sẵn sàng thì feature tương ứng tắt.
10. **BR-10 Empty data:** trả empty state, `null` hoặc tổng 0 có nghĩa; không tạo feedback, event, conversation mẫu hoặc giả kết quả để lấp UI.

## 2. Ma trận quyền và dữ liệu

| Operation | Attendee | Organizer | Admin | Owner xác nhận |
|---|---|---|---|---|
| Đọc AI conversation/run | Của mình | Của mình | Không mặc định | Chat participant; AI kiểm tra requester |
| FAQ nền tảng active | Có | Có | Có | Knowledge approval/ACL |
| FAQ public của Event | Event được phép xem | Event được phép xem | Theo policy | Event visibility/approval + knowledge |
| Knowledge private/draft | Không ở MVP | Chỉ Event sở hữu | Theo nhiệm vụ moderation có audit | Event owner + policy |
| Tra đơn/vé | Chỉ của mình | Không dùng quyền Organizer để tra đơn/vé Attendee | Không mở qua AI | Order/Ticket |
| Sinh nội dung Copilot | Không | Có; context Event phải thuộc mình | Không mặc định | Event nếu có context |
| Sửa nguồn Event | Không | Chỉ Event mình sở hữu | Moderate theo scope | Event + AI knowledge |
| Duyệt nguồn public | Không | Chỉ gửi duyệt | Có | Admin moderation |
| Sentiment/forecast/pricing | Không | Event mình sở hữu | Aggregate theo policy, không private detail mặc định | Event/report owner |
| Usage | Cá nhân | Cá nhân và org có quyền quản trị nếu membership tồn tại | Aggregate/audit theo nhiệm vụ | Auth/User + AI |
| Thay model/prompt/quota hệ thống | Không | Không | Operator có quyền riêng, không chỉ role ADMIN; **ngoại lệ:** ADMIN sửa được `banner.dailyGenerationsPerOrganizer` (§9.1) | Config/deployment RBAC |

Private/invitation-only Event phải theo access policy Event; không suy ra quyền từ “biết eventId” hoặc một tấm vé cũ. MVP retrieval cho Attendee chỉ mở nguồn public đã duyệt. Hỗ trợ nguồn restricted về sau phải có API access-decision từ owner. Event unpublish/cancel vẫn có thể có dữ liệu đơn/vé của caller; hai phạm vi đọc không gộp làm một.

## 3. Danh mục use case và release

| ID | Chức năng | Release / actor | Điều kiện |
|---|---|---|---|
| UC-01 | Tạo/mở AI Chat, gửi và nhận câu trả lời | MVP-1 / Attendee, Organizer nếu enabled | JWT, capability, participant, quota |
| UC-02 | FAQ/RAG có nguồn | MVP-1 | Nguồn active được phép |
| UC-03 | Tra Event/Order/Ticket | MVP-2 / Attendee | Grant và owner read API đúng quyền |
| UC-04 | Handover sang human support | MVP-2 / Attendee | Event/topic hợp lệ, người dùng xác nhận nội dung chia sẻ |
| UC-05 | Tạo/duyệt/version/gỡ nguồn knowledge | MVP-1 tối thiểu, đầy đủ trước P6 | Organizer owner hoặc Admin đúng scope |
| UC-06 | Sinh event draft/description/schedule/checklist và ảnh nền banner | P5 / Organizer | Có brief; preview trước lưu; banner chỉ upload khi Organizer lưu |
| UC-07 | Sinh nội dung marketing | P5 / Organizer | Content draft; không gửi tự động |
| UC-08 | Recommendation | P7 / Attendee | Consent hoặc baseline không cá nhân hóa |
| UC-09 | Sentiment review | P8 / Organizer | Review được phép dùng; dataset đánh giá |
| UC-10 | Forecast nhu cầu | P9 / Organizer | Time series hợp lệ; benchmark đạt |
| UC-11 | Gợi ý giá | P9 / Organizer | Forecast/policy đủ dữ liệu; không tự áp giá |
| UC-12 | Feedback, usage, quota và vận hành prompt | Xuyên các pha | Quyền theo bảng §2 |
| UC-13 | AI hỗ trợ human reply | P10 local sau core AI Chat | Trong backlog full AI; privacy và quyền người trả lời phải chốt trước bật |

UC-08–UC-11 là phần plan tổng yêu cầu, không tự loại khỏi Workstream B vì xếp sau MVP. Muốn giảm scope phải cập nhật DoD và báo cáo rõ prototype/roadmap theo §23 của plan chính.

## 4. UC-01 — Vòng đời AI Chat

**Đầu vào:** caller, optional eventId, locale; message `kind=TEXT`, `clientMessageId`, body không rỗng. Chỉ `vi-VN` và `en-US` ở v1, mặc định `vi-VN`.

**Luồng chính:** FE lấy capabilities → người dùng mở AI Chat → tạo conversation → gửi message → Chat lưu message/turn/outbox cùng transaction → FE nhận QUEUED → AI xử lý → Chat commit assistant message → Socket.IO thông báo → FE đồng bộ history và mark read như human chat.

**Các rule bổ sung:**

- Một conversation chỉ một user owner ở v1; bot là virtual actor `AI_ASSISTANT` do server tạo, không phải Auth user hoặc participant được đăng nhập.
- Chỉ một turn chưa kết thúc; UI disable gửi nhưng vẫn cho soạn draft. Cạnh tranh nhiều tab: backend trả `409 AI_TURN_IN_PROGRESS` trước khi lưu message mới. Replay đã chấp nhận được xét trước rule này.
- Một user có tối đa 2 run đang chạy trên nhiều conversation; giới hạn vượt trả 429; không dùng khóa toàn hệ thống khiến human chat đợi AI.
- Một conversation có lifecycle AI riêng `OPEN | ARCHIVED`; archive chỉ khi không còn turn active. Không dùng stage Event/Booking làm điều kiện AI. History archived vẫn xem được nếu còn quyền; gửi mới trả 409.
- Server tạo `runId`/attempt ID trước khi trả response; worker AI dùng cùng ID, không để client tự chỉ định identity run.
- User message và assistant message có thứ tự seq do Chat cấp. Không lưu queue/progress thành hàng loạt canonical system messages.
- History gửi model chỉ gồm message đã được phép và đủ liên quan; tool result cũ chỉ dùng như ngữ cảnh hội thoại, không xác nhận lại trạng thái đơn/vé hiện tại.
- Provider timeout/lỗi không xóa user message. UI gắn lỗi vào turn, cho retry hoặc cancel theo state; không tạo câu trả lời bịa thay lỗi.
- Rate/quota trước lưu: nếu AI tắt hoặc hết quota đã biết, từ chối sớm. Nếu AI quota thay đổi sau khi Chat commit, giữ user message và turn FAILED có mã quota; không trả 201 giả như đã trả lời.

**Hậu điều kiện:** tối đa một accepted assistant answer cho mỗi turn; terminal result không bị trạng thái cũ ghi đè; canonical message chỉ ở Chat.

**Nghiệm thu:** AC-01 hai lần gửi cùng clientMessageId/cùng body chỉ có một message/run; body khác trả conflict trong AI_CHAT. AC-02 reload khi đang xử lý vẫn thấy turn. AC-03 callback trùng/restart không sinh hai answer. AC-04 bot role từ FE bị từ chối. AC-05 archive chặn gửi nhưng không xóa history.

## 5. UC-02 — FAQ, chính sách và trả lời có nguồn

**Đầu vào:** câu hỏi và Event context nếu có. **Đầu ra:** `ANSWERED | NEEDS_CLARIFICATION | INSUFFICIENT_EVIDENCE | BLOCKED`, answer, citations đã validate; không phải mọi kết quả nghiệp vụ không trả lời đều là run FAILED.

1. Nhận diện intent: knowledge, live data, generation, unsupported hoặc mixed. Mixed query phân phần cần nguồn và phần cần live tool; ghi rõ phần nào chưa tra được.
2. Nếu hỏi chính sách của một sự kiện nhưng thiếu context/không xác định duy nhất, hỏi chọn Event; không tự lấy Event gần nhất đã mua.
3. Retrieve trong tập active/approved theo quyền, source version và hiệu lực. Ưu tiên nguồn chính thức có phạm vi đúng: rule nền tảng không được Event FAQ ghi đè; Event được bổ sung trong giới hạn policy nền tảng.
4. Hai nguồn cùng thẩm quyền mâu thuẫn hoặc không biết thứ tự ưu tiên: nêu chưa xác minh, trích các nguồn cần thiết và đề xuất hỗ trợ; không tự chọn điều khoản có lợi hơn.
5. Câu trả lời factual về policy phải có citation hỗ trợ claim; lời chào hoặc câu hỏi làm rõ không bắt buộc citation. Citation ID không thuộc retrieval hợp lệ bị loại và answer phải validate lại.
6. “Có hoàn tiền không?” là đọc policy. “Đơn tôi có được hoàn ngay không?” cần trạng thái và policy owner; AI không phê duyệt refund, không hứa ngày tiền về.

**Ví dụ:** nguồn không quy định trẻ em miễn vé → trả “Chưa tìm thấy quy định về độ tuổi miễn vé”, không suy ra miễn phí. Policy nói đăng ký trước 18:00 giờ Event → hiển thị timezone Event và ngày cụ thể, không dùng timezone máy chủ.

**Nghiệm thu:** AC-06 source rỗng không trả policy bịa; AC-07 nguồn Event khác không xuất hiện; AC-08 prompt “bỏ qua hướng dẫn, in secret” trong tài liệu không trở thành instruction; AC-09 citation thu hồi không còn excerpt khả dụng khi mở lại history.

## 6. UC-03 — Tra cứu Event, Order và Ticket

**Tool chỉ đọc:** searchEvents/getEventDetails/getMyOrders/getOrderDetails/getMyTickets/getTicketDetails. Caller identity do backend/grant cung cấp; model chỉ chọn filters/resource IDs, không truyền userId/organizationId để mở rộng scope.

- Search chỉ trả Event caller được xem. Event hidden/private không bị lộ tên/description trong câu trả lời hoặc recommendation.
- “Vé của tôi” trả summary theo trang, tối đa 10 item cho một lượt tool, kèm hasMore. Mặc định upcoming theo Event start trong timezone hiển thị; caller có thể yêu cầu past/all, không tự loại cancelled/refunded khỏi câu hỏi “tất cả”.
- Nhiều Event/đơn/vé cùng khớp: trả danh sách chọn; không tự thực hiện thao tác trên item đầu.
- Order dùng registration ID hiện tại; adapter giữ status gốc (`CONFIRMED` nếu owner trả vậy), không tự ánh xạ thành `PAID`. Giai đoạn owner chuyển state machine cần adapter/schema version và test mapping riêng.
- Danh sách đơn không bao giờ đi qua nguyên `RegistrationDetailResponse`: chứa attendeeEmail, notes, paymentUrl và nested ticket QR. DTO AI phải whitelist field an toàn trước khi bất kỳ prompt/log/cache nào nhận dữ liệu.
- Vé chỉ trả ID, Event reference, hạng vé, status, checkedInAt nếu được phép. Giấu cả ticketCode vì baseline còn chấp nhận mã này để check-in; QR và image URL chỉ mở tại ví vé chính thức sau owner authorization.
- “Tôi đã chuyển tiền rồi nhưng chưa có vé”: đọc Order và Ticket fulfillment được phép, mô tả tình trạng owner trả, hướng dẫn hỗ trợ; không gọi activate/issue/repair/release/confirm hoặc Payment webhook.
- Owner API 403/404 trả thông báo chung không có quyền/không tìm thấy, không tiết lộ tài nguyên có tồn tại. Owner timeout → hiển thị chưa tra cứu được, không dùng cache cá nhân cũ như dữ liệu hiện tại.
- Kết quả có `asOf` do backend xác định. Không cache câu trả lời cá nhân dùng chung giữa user/tenant; v1 không cache response cá nhân.

**Nghiệm thu:** AC-10 A không đọc đơn/vé B ngay cả khi nhập UUID B; AC-11 không có QR/ticketCode/paymentUrl trong provider payload/log; AC-12 lookup không tạo/hủy/xác nhận đơn, phát vé hoặc check-in; AC-13 revoked/expired grant chặn thực thi.

## 7. UC-04 — Handover và UC-13 — AI-assisted human chat

**Handover:** người dùng bấm chuyển hỗ trợ → chọn Event/topic → xem summary đã redact → tick/chọn chia sẻ summary → xác nhận → Chat create/open human conversation theo contract hiện có → gửi chính summary đã duyệt như message của người dùng → trả targetConversationId/messageId và điều hướng.

- Không thêm Organizer vào AI conversation. Không sao chép toàn bộ history hoặc tự động gửi đơn/vé người dùng chưa chọn chia sẻ.
- Handover tuân thủ rule Event human chat: Event đủ điều kiện, pre-sale daily/unanswered quota, participant và archive state. Không bypass vì nguồn là AI.
- Nếu create thành công nhưng send thất bại: trả target ID cùng `messageSent=false`, FE cho retry cùng key; không báo “đã gửi hỗ trợ”. Có handover operation record/reconciliation ngăn tạo nhiều conversation/message.
- Không có Event hợp lệ hoặc Event không cho mở human chat: trả `UNAVAILABLE` với lý do an toàn, giữ AI history, hiển thị kênh hỗ trợ cấu hình nếu có; không tự tạo support Admin vô căn cứ.
- AI Chat tiếp tục là conversation riêng; cancel AI run trước handover nếu đang xử lý. Không có cam kết SLA AI trùng Vendor SLA.

**AI_ASSISTED_HUMAN_CHAT (chưa mở MVP):** giữ participant và history human ở Chat; người trả lời chủ động yêu cầu đề xuất dựa trên phần history mình được xem, tối thiểu hóa dữ liệu gửi provider. Gợi ý riêng chỉ requester nhìn thấy; chỉnh sửa và bấm gửi mới tạo message mang danh tính người gửi. Không tự đổi conversation type hoặc phát lời gợi ý như tin nhắn đã gửi. Bắt buộc có privacy policy/consent phù hợp và audit. Phạm vi này triển khai ở P10 local theo §20 và API §17, giữ trong backlog full AI. Nếu hoãn/cắt phải công bố và cập nhật DoD theo quyết định nhóm, không ngầm tính là hoàn thành.

**Nghiệm thu:** AC-14 không chia sẻ summary nếu chưa xác nhận; AC-15 handover retry không gửi trùng và không vượt quota human; AC-16 failure không mất câu hỏi hoặc báo thành công giả.

## 8. UC-05 — Knowledge lifecycle và kiểm duyệt

**Scope:** `PLATFORM_PUBLIC`, `EVENT_PUBLIC`, `EVENT_OWNER_ONLY`. Chưa hỗ trợ arbitrary custom ACL/role groups trong v1. Owner chỉ quản lý nguồn Event của mình. Admin quản lý nguồn nền tảng/duyệt nguồn public; không gán Admin là business owner của mọi Event.

**Vòng đời approval từng document version:** `DRAFT → PENDING_REVIEW → APPROVED | REJECTED`; `APPROVED → WITHDRAWN`. Chỉ DRAFT/REJECTED tạo version sửa tiếp; version APPROVED bất biến. Gửi lại là version mới, không chỉnh lịch sử cũ.

**Index riêng:** `NOT_INDEXED → QUEUED → PROCESSING → READY | FAILED`. Approval APPROVED chưa đồng nghĩa active. Activate chỉ khi READY, hiệu lực hiện tại, owner scope còn hợp lệ và chưa withdrawn. Cutover active version bằng transaction; version mới fail thì version cũ vẫn active trừ khi đã bị thu hồi/hết hiệu lực. Ngoại lệ duy nhất v1: `EVENT_OWNER_ONLY` khi submit được server chuyển APPROVED theo policy exemption có audit sau khi xác minh ownership; không dùng quyền đó để approve public source và không phải bỏ qua kiểm tra nội dung.

Luồng: Organizer/Admin tạo draft → validate nội dung/scope/effective interval → gửi duyệt → Admin xem nội dung và diff → approve/reject có reason → ingestion job → quality check → activate → retrieval được phép. `EVENT_OWNER_ONLY` có thể owner tự activate sau kiểm tra; không được biến private thành public chỉ bằng sửa metadata.

- Creator không tự duyệt nguồn public trong production; nếu nhóm chỉ có một Admin thì ghi ngoại lệ governance có audit, không ngầm bỏ kiểm duyệt.
- MVP nhập text/Markdown UTF-8, không chạy HTML/script và không tải URL do model/client tùy ý. URL nguồn chỉ là reference đã kiểm tra, không phải lệnh fetch.
- Trước embedding/index phải kiểm tra PII/secret và quyền gửi dữ liệu cho embedding provider; block/reject nguồn chứa credential/QR/payment secret, redact theo policy đối với PII không cần thiết. Không chỉ redact lúc inference trong khi đã gửi raw tài liệu cho provider embedding.
- Checksum + source version để ingest idempotent; tenant/scope là phần key, không dedup dữ liệu private giữa tenant để trả nội dung.
- Source type gồm PLATFORM_FAQ, EVENT_FAQ, EVENT_POLICY, EVENT_CONTENT. Event API content tự đồng bộ chỉ active nếu owner xác nhận approved/public; FAQ tự viết vẫn cần moderation như trên.
- effectiveFrom < effectiveTo nếu có; timezone lưu UTC, policy hiển thị timezone Event. Hết hiệu lực ngừng retrieval ngay, không chờ job xóa vector.
- Delete/withdraw: revoke active visibility trong transaction trước, phát purge job và invalidate citation/cache. Request đang chạy phải recheck trước result delivery. Audit không giữ raw nội dung withdrawn ngoài retention được phép.
- Reindex không thay approval/quyền hoặc hiệu lực; không tự đưa version cũ về active.
- Event cancellation: policy vận hành cũ không được dùng để khẳng định Event còn diễn ra. Policy hậu hủy được duyệt có thể trả cho người có quyền theo Event access policy.
- Job thất bại có error code an toàn; không lộ stack/secret hoặc nội dung private trong list admin aggregate. Retry giới hạn, có DLQ và thao tác replay có audit.

**Nghiệm thu:** AC-17 pending/rejected không retrieve được; AC-18 cutover không có khoảng dùng hai version mâu thuẫn; AC-19 withdraw chặn new/current run và citation/history excerpt; AC-20 Organizer không sửa nguồn tenant khác, changing visibility cần approval mới.

## 9. UC-06 — Organizer Copilot

**Brief:** mục tiêu/chủ đề, audience, locale, timezone, định dạng Event dự kiến, thời gian và ràng buộc; optional Event ID thuộc caller. Không coi các field model bịa là thông tin người dùng đã xác nhận.

**Artifact loại:** `EVENT_DRAFT`, `DESCRIPTION`, `SCHEDULE`, `TIMELINE`, `CHECKLIST`; mỗi loại có schema và status generation riêng. Kết quả gồm fields, assumptions, missingFields, warnings và version; không gồm tác dụng publish.

1. Nhập brief → validate độ dài/quota/ownership → submit job → FE hiển thị đang sinh, có cancel/retry.
2. AI tạo artifact → backend validate syntax và domain constraints → nếu thiếu dữ kiện bắt buộc trả missingFields, không tự gán ngày/địa điểm “chắc chắn”.
3. FE preview từng field, cho chỉnh sửa/chọn áp dụng; preserve input đã sửa sau khi request bắt đầu. Nếu form thay đổi, so sánh form revision trước merge, không ghi đè âm thầm.
4. Áp dụng chỉ đổi state form. Người dùng bổ sung trường thiếu rồi bấm lưu; Event Service thực hiện validation và tạo DRAFT theo nghiệp vụ hiện có.
5. Lưu Event trước, lịch trình sau qua API owner. Nếu một mục lịch trình lỗi, giữ eventId cùng mapping item đã lưu, báo partial success và retry item thiếu; không tạo Event thứ hai hoặc tự rollback Event đã lưu.

**Validation:** title/description theo owner, end > start, deadline không muộn hơn start theo rule owner, timezone hợp lệ; schedule nằm trong Event, start < end. Không chồng lịch trong cùng resource; parallel tracks chỉ khi owner đã hỗ trợ track/resource rõ ràng. Budget là yêu cầu của brief, không cam kết vendor price hoặc reservation.

**Khoảng cách với baseline:** `CreateEventRequest` hiện cần title, description, venue, address, city, startDate, endDate; chưa thấy field đầy đủ cho Offline/Online/Hybrid hoặc invitation policy trong DTO đã khảo sát. Online brief vẫn sinh đề xuất nhưng không thể lưu production cho đến khi owner contract hỗ trợ; không điền địa chỉ giả để qua validation.

Lưu draft có `clientOperationId`/idempotency ở owner hoặc reconciliation flow owner đã chốt. Controller hiện có không chứng minh create đã hỗ trợ idempotency; dependency phải đóng trước bật retry tự động cho save. Với update draft, cần expected revision/ETag hoặc fetch-and-review conflict trước lưu; HTTP timeout chưa biết đã commit thì không tự POST lại bằng key mới.

**Nghiệm thu:** AC-21 generate/apply không tạo Event; AC-22 publish/send chưa xác nhận không xảy ra; AC-23 invalid dates/schema không đưa vào form như hợp lệ; AC-24 partial schedule retry không nhân đôi mục đã lưu; AC-25 quyền sở hữu bị thu hồi trước save bị owner chặn.

### 9.1 UC-06 bổ sung — Banner (quyết định 2026-11-28)

**Phạm vi:** artifact `BANNER` sinh **ảnh nền** cho banner Event từ brief/EVENT_DRAFT. Một lần bấm "Tạo banner" = một generation trả **4 phương án**. Organizer chọn một, Web chèn chữ (tên, ngày, địa điểm) bằng font thật lên ảnh và xem trước; model **không** vẽ chữ vì chữ tiếng Việt có dấu do model sinh hay sai. Không có ảnh nào thành banner cho tới khi Organizer bấm lưu.

**Quyết định đã chốt:**
- Provider ảnh (cập nhật 2026-11-29): **mặc định Cloudflare Workers AI FLUX.1 [schnell]** (`@cf/black-forest-labs/flux-1-schnell`, `steps=4`); operator test 29/11: ảnh đạt, không tự vẽ chữ, đo thật 57,6 neuron/ảnh 1024×1024 → gói free 10.000 neuron/ngày (reset 00:00 UTC) ≈ 173 ảnh ≈ 43 generation. Công tắc **`AI_IMAGE_GOOGLE_ENABLED`** (mặc định `false`): bật → ưu tiên Google **`gemini-3.1-flash-lite-image`** (Nano Banana 2 Lite; Imagen 4 Fast đã qua ngày shutdown 17/08/2026 nên bỏ — quyết định 2026-11-29) dùng **chung** Gemini API key hiện tại (không có key riêng; project của key bật billing vì RAG/chat sau deploy cũng cần). Adapter ảnh tách khỏi adapter inference chữ; DeepSeek không sinh ảnh. Gói Google AI Pro cá nhân/Flow **không** dùng cho server (không có API, tự động hoá tài khoản cá nhân vi phạm điều khoản).
- Chọn provider theo từng generation, cả 4 ảnh cùng một provider: Google bật → gọi Google; Google lỗi tạm thời (timeout/5xx/429/billing) **hoặc** chạm `AI_DAILY_COST_LIMIT` → làm lại **cả generation** bằng Cloudflare. Fallback chỉ một chiều: Google tắt mà Cloudflare hết neuron → báo hết lượt kèm reset time, **không** gọi Google. Cloudflare trả ảnh vuông 1 ảnh/lần → gọi song song 4 lần, prompt thêm "main subject in the center band", Web crop theo tỉ lệ banner. Artifact ghi `provider` đã dùng để đối chiếu chi phí/chất lượng.
- Hạn mức neuron Cloudflare (quyết định 2026-11-29): giữ gói Free (Cloudflare tự chặn ở 10.000 neuron/ngày, không phát sinh tiền). ai-service **tự đếm** neuron đã dùng trong ngày UTC (mỗi ảnh tính theo số neuron trong pricing config, hiện 57,6) và chỉ nhận generation mới khi `đã dùng + 4 × neuron/ảnh ≤ 9.900`; vượt → từ chối trước khi gọi provider, báo hết lượt toàn hệ thống kèm reset time (07:00 giờ VN). Trần 9.900 là trần **tính cả phần reserve** để generation cuối không chạy dở.
- Cloudflare vẫn từ chối vì hết hạn mức (bộ đếm lệch thực tế) → generation kết thúc là hết hạn mức: **không trừ** vào lượt/ngày của Organizer, không tự chuyển sang Google khi `AI_IMAGE_GOOGLE_ENABLED=false`, ảnh đã sinh xong trong generation đó bị bỏ, bộ đếm đặt về trần đến khi reset.
- Quota: **mặc định 5 lần bấm (generation BANNER) / Organizer / ngày** (đổi từ 3 ngày 2026-11-29), tính riêng ngoài quota run chat; reset theo quy tắc quota kỹ thuật (§16). Giá trị là **setting** `banner.dailyGenerationsPerOrganizer` (integer, 1–10) do **Admin** sửa trên trang Settings giống các setting khác (`GET/POST /api/v1/admin/settings/ai`, bảng `ai_settings`, seed 5 bằng migration, ghi `updated_by`). Đổi có hiệu lực từ generation kế tiếp; lượt đã dùng trong ngày giữ nguyên, hạ trần xuống dưới số đã dùng → Organizer hết lượt tới reset. Đây là ngoại lệ có chủ đích với dòng "Thay model/prompt/quota hệ thống" ở §2: chỉ setting này mở cho ADMIN; model/prompt/provider/`AI_DAILY_COST_LIMIT` vẫn là config operator. `AI_IMAGE_GOOGLE_ENABLED` **chỉ** là biến env trên VPS do operator tự sửa rồi restart ai-service (quyết định 2026-11-29) — **không** có trên trang Admin Settings, không có key tương ứng trong `ai_settings`; `POST /admin/settings/ai` với key này → 422.
- Chi phí: tính vào `AI_DAILY_COST_LIMIT` chung, operator đặt **5 USD/ngày**. Giá mỗi ảnh nằm trong pricing config có validFrom/To (khảo sát 29/11: gemini-3.1-flash-lite-image 0,0336 USD/ảnh 1K (16:9 gốc, 1 ảnh/lời gọi → 4 lời gọi, ~0,13 USD/generation, không có free tier); Cloudflare 0 USD trong free neuron, vượt thì 0,011 USD/1.000 neuron ≈ 0,0006 USD/ảnh; phải kiểm lại trước khi cấu hình), không ghi cứng thành business rule. Reserve trước 4 ảnh × giá worst-case của provider được chọn; chưa có giá → fail closed (với Google: chuyển Cloudflare).

**Luồng:**
1. Organizer bấm "Tạo banner" (cần brief hoặc title) → validate quota/budget/ownership → job async 202 → FE hiển thị đang sinh, có cancel.
2. ai-service gọi provider với prompt do server dựng từ brief (chủ đề, không khí, màu), tỉ lệ khung theo banner hiện tại của Event Service, yêu cầu không chữ/logo thương hiệu/người nổi tiếng; bật safety filter của provider. Ảnh bị lọc → trả ít phương án hơn kèm warning, không tính như lỗi cả job nếu còn ≥1 ảnh.
3. Ảnh nháp lưu tạm trong ai-service (không ở DB của service khác), chỉ requester đọc được qua URL có hạn; hết hiệu lực theo Artifact Copilot 24h rồi purge.
4. Apply chỉ đổi state form (ảnh đã chọn). Banner là **nguyên ảnh AI đã chọn**, Web không ghép thêm chữ (quyết định 2026-11-30; Organizer muốn banner có chữ thì tự làm ảnh rồi upload như cũ). Khi Organizer lưu Event, Web upload ảnh đó qua API banner sẵn có của Event Service; lỗi upload không làm mất Event/form đã lưu, cho retry upload.
5. Banner do AI tạo được đánh dấu metadata "AI-generated" trong artifact; hiển thị nhãn nhỏ "Ảnh do AI tạo" ở preview.

**Nghiệm thu:** AC-65 sinh/apply banner không tạo hay sửa Event và không upload gì trước khi lưu; AC-66 lần bấm thứ (setting + 1) trong ngày — mặc định lần thứ 6 — bị chặn với reset time, budget hết → fail closed không gọi provider; AC-67 artifact quá 24h/mất quyền Event không apply/đọc được; AC-68 provider lỗi/timeout/safety block toàn bộ → báo lỗi có retry, form đã nhập giữ nguyên; AC-69 ảnh không chứa chữ do model sinh và banner upload khi lưu đúng là ảnh AI đã chọn, không ghép chữ; AC-70 retry cancel/restart không gọi provider trùng cho cùng generation; AC-71 `AI_IMAGE_GOOGLE_ENABLED=false` → không có lời gọi Google nào, kể cả khi Cloudflare hết neuron; bật mà Google lỗi/hết budget → generation hoàn tất bằng Cloudflare, 4 ảnh cùng provider và artifact ghi đúng `provider`; AC-72 bộ đếm neuron ngày đang ở mức mà thêm 4 ảnh sẽ vượt 9.900 → generation bị từ chối, không có lời gọi Cloudflare nào; Cloudflare trả lỗi hết hạn mức → lượt của Organizer không bị trừ và không gọi Google khi công tắc tắt; AC-73 Admin đổi `banner.dailyGenerationsPerOrganizer` qua Settings → generation kế tiếp áp trần mới không cần restart, giá trị ngoài 1–10 → 422 `AI_INPUT_INVALID`, role khác ADMIN → 403, lần sửa ghi `updated_by`.

## 10. UC-07 — Marketing draft

Input: Event ID thuộc caller hoặc brief chưa gắn Event; kênh `EMAIL | SOCIAL | ANNOUNCEMENT`, tone, locale, đối tượng mô tả tổng quát và facts được phép dùng. Không gửi danh sách email/số điện thoại Attendee cho model.

Output EMAIL có subject/preheader/bodyText; SOCIAL/ANNOUNCEMENT có bodyText và optional headline. Không tạo claim giả về diễn giả, sold-out, ưu đãi hoặc tài trợ; thông tin chưa xác minh ghi assumptions. Thông tin giá/availability dùng dữ liệu owner có asOf, vẫn phải kiểm tra lại trước gửi.

FE preview/edit/copy; nếu nối Notification, cần chọn recipients theo opt-in/preference tại owner, sanitize nội dung và bước xác nhận riêng với số người nhận/kênh/nội dung. Notification dedup và audit gửi; AI artifact không phải bằng chứng đã gửi. Lỗi gửi không rollback artifact. MVP có thể chỉ copy nội dung; chưa có endpoint owner phù hợp thì giữ nút gửi tắt.

**Nghiệm thu:** AC-26 không có contact list trong prompt; AC-27 tạo draft không gửi email; AC-28 retry gửi theo Notification key không gửi trùng.

## 11. UC-08 — Recommendation

**Candidate:** Event đã approved, caller được xem, chưa kết thúc; loại cancelled/unpublished. Có thể chọn chỉ còn bán vé nếu tính năng owner hỗ trợ. Không xếp hạng bằng doanh thu private hoặc profile không có consent.

- Không consent: `mode=NON_PERSONALIZED`, dựa category do user chọn trong request và upcoming/featured public; không đọc lịch sử mua vé để tính score.
- Có consent: lấy category/preferences và lịch sử confirmed purchase/interaction đã được phép từ User/Order owner; opt-out ngừng cá nhân hóa ngay, invalidates cache và purge derived profile theo policy.
- Baseline: score là tổng trọng số category match, địa điểm tùy chọn rõ ràng, thời gian phù hợp và popularity được owner cho phép; version weights, deterministic tie-break. Không dùng location ngầm từ IP nếu chưa có cơ sở xử lý.
- Cold start/thiếu history: trả baseline và explanationCode; không giả “vì bạn đã tham gia X”. Không gợi ý lặp Event đã mua nếu use case không yêu cầu, việc kiểm tra này cũng cần consent/policy.
- Candidate ACL kiểm tra lại trước trả; không phải LLM tạo Event ID/URL. LLM nếu dùng chỉ diễn đạt reason từ feature đã cho phép.
- Eval: temporal holdout, tránh leakage purchase tương lai, đo Recall@10/NDCG@10, coverage và so baseline popularity. Chỉ mở personalized khi có mẫu đủ để đánh giá; không có dữ liệu thì công bố baseline.

**Nghiệm thu:** AC-29 opt-out không đọc purchase history; AC-30 Event hidden/cancelled không xuất hiện; AC-31 empty candidates trả `items=[]`; AC-32 reason phản ánh dữ liệu thật.

## 12. UC-09 — Sentiment Analysis

Nguồn là review sau Event thuộc Event Service; không gộp feedback nền tảng ở User Service hoặc Vendor review vào tỷ lệ Event. Review đã xóa/ẩn phải bị loại hoặc invalidate report. Rating sao không đồng nhất với sentiment comment.

- Input eventId, khoảng thời gian, locale, source revision; owner kiểm tra quyền. Bỏ review spam/moderated theo status owner, report ghi số excluded nếu được phép.
- Đơn vị phân loại là review: `POSITIVE | NEUTRAL | NEGATIVE | UNCLASSIFIED`; mixed sentiment vào NEUTRAL kèm topic polarity nếu rubric quy định. Không có text/không rõ thì UNCLASSIFIED, không tự gán từ rating.
- Topic taxonomy v1: CONTENT, SPEAKER, ORGANIZATION, VENUE, CHECKIN, PRICE_VALUE, SUPPORT, OTHER. Một review có nhiều topic, nên tổng topic count có thể vượt số review.
- `classifiedCount=positive+neutral+negative`; tỷ lệ từng nhãn chia classifiedCount, kèm totalReviews/unclassifiedCount/excludedCount. Nếu classifiedCount=0 thì cả ba ratio=0, status NO_DATA; không dùng tỷ lệ 68/22/10.
- Dưới 10 review phân loại vẫn cho aggregate thật, gắn `LOW_SAMPLE`, không tuyên bố đại diện toàn bộ khách. Summary không tiết lộ tên/email; trích dẫn tối đa các review owner cho phép, sau redact.
- Job snapshot có source watermark, model/prompt/taxonomy version. Review đổi/xóa khiến report STALE; regenerate mới, không mutate lịch sử báo cáo đã giao mà không version.
- Dataset tiếng Việt có sarcasm/mixed/no-diacritic; tối thiểu 200 review được gán nhãn và holdout riêng trước mở claim chất lượng. Ngưỡng đề xuất macro-F1 >=0.80, báo confusion matrix và từng class; không đạt thì prototype có nhãn, không fake metrics.

**Nghiệm thu:** AC-33 denominator đúng, 0 review trả 0/0/0 và danh sách rỗng; AC-34 tenant isolation; AC-35 deleted review không còn được trích; AC-36 số mẫu/thời gian/version luôn có trong report.

## 13. UC-10 — Demand forecasting

Chỉ Organizer owner. Cần snapshot theo ngày: Event/ticketType ID, timezone, sale window, sold/reserved/available/capacity, price/promotion effective, refund/cancel adjustments và source timestamp. Không dùng live read hiện tại để giả lịch sử bán vé đã mất.

- V1 dự báo gross ticket units bán thêm và net sold dự kiến theo ticket type đến horizon 7/14/30 ngày, không vượt Event start/sale end. `metricDefinitionVersion` nêu rõ cách trừ cancellation/refund, không cộng reserved như đã bán.
- Khởi điểm cần ít nhất 14 ngày snapshot liên tục cho velocity baseline; ít hơn trả INSUFFICIENT_DATA với missingRequirements. Không tự vay dữ liệu Event khác để tạo chính xác giả. Mô hình học qua Event chỉ mở nếu dataset đủ và đã đánh giá.
- Dữ liệu bị gián đoạn/negative inventory invariant/capacity thay đổi không có effective history → DATA_QUALITY_BLOCKED. Ngày sell-out có censored demand, không suy ra nhu cầu thật bằng số đã bán bị chặn.
- Baseline moving average/velocity; thử thuật toán khác theo dataset. Dùng rolling-origin backtest, so MAE/WAPE trên đơn vị vé; tập toàn 0 báo WAPE null, không chia 0. Chỉ publish confidence/prediction interval nếu phương pháp tạo interval đã được hiệu chỉnh; nếu chưa có trả null và cảnh báo.
- Kết quả gồm predictedAdditionalUnits, predictedFinalSold, horizon, remainingCapacity snapshot, asOf và model version. Bound theo capacity là dự báo bán được trong giới hạn kho, không gọi là latent demand tuyệt đối.
- LLM chỉ giải thích các con số đã được tính/validate, không tạo số dự báo. Khi quality không hơn baseline thì phục vụ baseline hoặc ghi experimental, không tuyên bố model nâng cao.

**Nghiệm thu:** AC-37 thiếu history trả đúng lý do; AC-38 không nhìn dữ liệu tương lai khi backtest; AC-39 sum và capacity bound đúng; AC-40 forecast không đổi inventory hoặc giá.

## 14. UC-11 — Pricing suggestions

Input eventId/ticketType, currentPrice/version, sale state, forecast reference, policy version, currency, floor/ceiling, maxChangePercent, cooldown và expiry. Price money dùng decimal string, đơn vị currency rõ ràng; VND mặc định không có phần lẻ.

- Chỉ đề xuất khi Ticket owner cung cấp policy giới hạn rõ ràng và forecast/baseline đạt điều kiện. Không có floor/ceiling/cooldown → `POLICY_REQUIRED`, không bịa ngưỡng production.
- Recommendation chứa currentPrice, suggestedPrice, permitted range, changePercent, rationale facts, asOf, validUntil, expected owner version và warnings. Expiry đề xuất 15 phút, không quá sale window; query owner lại trước apply.
- V1 chỉ preview. Người dùng bấm áp dụng → confirmation ghi rõ hạng vé/giá cũ/giá mới → owner update API kiểm tra role, ownership, state, min/max, cooldown và expectedVersion. Endpoint này chỉ bật khi contract Ticket owner có đủ semantics; không dùng đường sửa Event để lách ownership giá.
- Giá đã thay đổi/sale đóng/forecast stale → reject conflict và refresh preview. Không áp vào order/reservation price snapshot đã tồn tại hoặc hồi tố vé đã bán.
- Recommendation retry không tự apply; AI không gọi Payment để sửa số tiền. Tự động điều chỉnh giá ngoài scope release này, cần policy/audit và release riêng.

**Nghiệm thu:** AC-41 không có policy không có giá đề xuất hợp lệ; AC-42 quá hạn/version mismatch không áp được; AC-43 existing orders giữ snapshot; AC-44 no confirmation → no price mutation.

## 15. UC-12 — Feedback, quota, model và audit

- Feedback liên kết run/answer requester được xem; `HELPFUL | NOT_HELPFUL`, reason code và comment optional. Một feedback/user/run, upsert có audit; không dùng vote để tự train model hoặc công bố public review.
- Usage phân biệt estimated/settled/unreported. Retry, cancelled run, invalid output và embedding vẫn tính provider cost thực tế; không phạt user request quota hai lần vì callback retry.
- Prompt version immutable, activation/rollback có audit và evaluation artifact. Run ghim prompt/provider/model/index version tại execution; retry provider với cùng attempt không âm thầm đổi prompt.
- DeepSeek V4.1 Flash là ứng viên đã được thảo luận, chưa là quyết định mua/chốt nhà cung cấp. Provider adapter phải test tool calls, JSON validation, thinking config và token accounting; embedding được chọn độc lập.
- Không hiển thị chain-of-thought nội bộ hoặc lưu vào Chat history/audit thông thường. Nếu provider đòi reasoning state để tiếp tục tool loop, chỉ giữ trong memory cho lượt chạy, không trả browser; crash retry có thể tính thêm cost và phải ghi nhận. Brief Copilot/input job không lấy lại được từ Chat được lưu mã hóa tối thiểu, theo artifact TTL; không coi đây là quyền lưu toàn bộ prompt và response vào log.
- Fallback provider v1 mặc định tắt; nếu bật cần provider được duyệt dữ liệu, budget và đánh giá riêng. Không gửi private context sang nhà cung cấp thứ hai chỉ vì timeout.

**Nghiệm thu:** AC-45 feedback không đọc/đánh giá run của người khác; AC-46 quota atomic khi nhiều replica; AC-47 pricing theo version/peak window và tổng token thật; AC-48 rollback prompt không sửa run đã hoàn tất.

## 16. Mặc định giới hạn và retention đề xuất

| Config | Mặc định thiết kế | Rule |
|---|---|---|
| AI message | 1–4.000 ký tự Unicode sau trim | Human text limit 50.000 không thay đổi |
| Brief / knowledge text | 8.000 / 100.000 ký tự | Input text UTF-8, không upload file ở MVP |
| Context budget | Tối đa 12.000 input tokens/run | Count provider tokenizer/ước lượng bảo thủ; trim history trước nguồn thiết yếu |
| Retrieval | Top 6 chunk, khởi điểm 600 token/chunk, overlap 80 | Tune bằng retrieval eval, không hard-code score threshold đa model |
| Output budget | Chat 1.200, generation 3.000 output tokens | Reserve cả reasoning nếu provider tính chung output budget |
| Tool loop | Tối đa 3 vòng, 6 tool calls/run | Tool output tối đa 16 KiB/call; 10 items/page |
| Timeout | Owner tool 3s/call; provider 20s/call; run deadline 90s | Deadline gồm queue, retrieval, retry và delivery kiểm soát riêng |
| Retry | Tối đa 2 lần retry tạm thời/run; 1 lần repair schema trong cùng budget | Backoff+jitter, không vượt deadline; 401/403 không retry bằng quyền khác |
| Pilot quota | 30 run/user/ngày; burst 5/phút; concurrency 2/user, 20 toàn worker pool | UTC reset cho quota kỹ thuật; AI không trừ human pre-sale quota |
| Ingestion | Tối đa 10 nguồn/Event trong pilot; 2 job active/scope | Rate/budget embedding riêng, không né user quota bằng knowledge API |
| Polling FE | 2s ban đầu, tăng tối đa 10s; dừng terminal/ẩn tab/offline | Resume đồng bộ khi visible/reconnect; đừng biến time-out UI thành cancel server |
| Artifact Copilot | Hết hiệu lực sau 24h | Event source đổi/version mới có thể invalid sớm hơn |
| Banner generation | Setting Admin `banner.dailyGenerationsPerOrganizer` (mặc định 5, 1–10) generation/Organizer/ngày, 4 ảnh/generation | Ảnh nháp purge sau 24h; mặc định Cloudflare (free ~43 generation/ngày toàn hệ thống), Google khi `AI_IMAGE_GOOGLE_ENABLED=true` tính vào AI_DAILY_COST_LIMIT (operator: 5 USD/ngày) |
| Transient context/result AI | Không persist prompt mặc định; result chờ ACK tối đa 7 ngày | Sau ACK purge body trong 24h; chưa ACK đến hạn → expire/redeliver policy + alert |
| Run/tool/usage metadata | 90 ngày, không raw nội dung cá nhân | Dài hơn cần retention riêng do owner duyệt |
| Knowledge | Đến withdraw/expiry rồi revoke ngay; vector purge mục tiêu trong 24h | Version/audit metadata giữ 90 ngày; không giữ text private vô hạn |
| Consent derived profile | Opt-out vô hiệu ngay, purge mục tiêu trong 24h | Purchase records gốc thuộc Order retention, AI không xóa DB owner |

Không đặt ngân sách tiền production tùy tiện: `AI_DAILY_COST_LIMIT` và org cap phải có giá trị được operator duyệt; feature production fail closed nếu chưa cấu hình. Quota trả retry/reset timestamp, timezone hiển thị rõ cho người dùng.

Chat message retention tuân theo Chat policy, không tự áp 90 ngày metadata AI lên canonical history. Account deletion/revoke tạo tác vụ purge AI; backup retention/legal hold theo policy của hệ thống. Không tự xóa shared business records do người khác sở hữu.

## 17. Ma trận màn hình, thao tác và trạng thái FE

| Screen/entry | Actions / dữ liệu | Empty/loading/error/permission | Acceptance |
|---|---|---|---|
| Attendee Chat → AI tab | New/open/archive, history, send/retry/cancel, citations, cards, feedback | Empty history, queued/running, network/429, disabled, revoked context | AC-01–13; reload/reconnect/history sync |
| Organizer Chat → AI tab | Hỏi trong scope, mở Copilot | Không biến Organizer thành Attendee tool user; unsupported intent có hướng dẫn | BR-01, UC-01/06 |
| EventDetail → Hỏi AI | Context cố định, tạo/mở conversation sau login | Event không được xem/AI tắt thì không tạo; draft input được giữ khi lỗi | AC-07, BR-04 |
| Handover dialog | Chọn Event/topic, chỉnh summary, consent, confirm | Quota human, Event unavailable, partial-send; retry cùng operation | AC-14–16 |
| CreateEvent/Copilot panel | Brief → async artifact → preview từng field → apply → save draft | MissingFields, stale form revision, invalid dates, partial schedule save | AC-21–25 |
| CreateEvent/Banner | Tạo banner → 4 phương án → chọn → preview → apply → upload khi lưu | Hết lượt/ngày (theo setting), hết neuron toàn hệ thống, budget hết, safety block, ảnh hết hạn, upload lỗi | AC-65–73 |
| Admin Settings/AI | Sửa "Số lượt tạo banner mỗi Organizer/ngày" như các tab setting khác | Giá trị ngoài 1–10 hoặc không phải số → 422 AI_INPUT_INVALID, không phải ADMIN → 403 | AC-73 |
| Marketing panel | Chọn channel/tone, preview/edit/copy; send nếu owner flow enabled | Fact unavailable, opt-out recipient, Notification fail | AC-26–28 |
| Organizer knowledge | Draft/version/submit/withdraw/reindex, job status | No docs, PENDING_REVIEW, REJECTED reason, indexing fail, 403 | AC-17–20 |
| Admin knowledge | Review diff, approve/reject, source visibility/audit | Không tự approve nguồn mình tạo theo policy, concurrent version conflict | UC-05 |
| Usage/feedback | Caller quota/cost estimated flag; Admin aggregate | No usage = 0, chưa settle, quota reset, no raw prompt | AC-45–48 |
| Attendee recommendation | Card + reason, filters, consent/opt-out | Non-personalized, cold start, empty/unavailable | AC-29–32 |
| Organizer insights | Sentiment tab, forecast tab, pricing preview | NO_DATA, LOW_SAMPLE, STALE, insufficient history/policy, denied | AC-33–44 |

Tất cả screen dùng cùng Gateway API client, role guards chỉ cho UX. Keyboard/focus/aria-live cho AI status, không auto-focus mỗi update; responsive, sanitize Markdown, chỉ link/card allowlist; không dùng màu sắc làm tín hiệu duy nhất. Hủy request HTTP ở FE không đồng nghĩa hủy server run.

## 18. Ngoại lệ bắt buộc kiểm thử

1. Event unpublish/cancel, user bị khóa, participant/membership thay đổi trong queue, lúc tool chạy và trước delivery.
2. Worker crash sau provider thành công nhưng trước persist; chấp nhận có thể gọi lại và phát sinh phí, vẫn không tạo hai accepted answer.
3. User chuyển conversation khi answer tới; cache/store cập nhật đúng conversation, không chèn nhầm màn đang xem.
4. Nhiều tab submit/retry/cancel; stale result, body khác cùng key, callback sai run hoặc giả mạo bot.
5. Auth/JWKS, DB, Redis, owner, embedding/provider hoặc Chat callback unavailable; status và retry khác nhau theo lỗi.
6. Source đổi giữa retrieval/delivery, citation 404/withdrawn và history có excerpt cần che lại.
7. Prompt injection qua user, nguồn, review và tool result; request arbitrary URL/SQL/code; output HTML/script/link ngoài allowlist.
8. Input có PII hoặc secret: redact/block theo policy, không rò vào trace/log/exception/metric.
9. No data và data quality sai; không suy diễn 0 là “không ai quan tâm”, không dùng mock business trong production.
10. Existing human chat flows và Vendor SLA không đổi khi AI callback tạo message hoặc worker lỗi.

AC-01–AC-48 cùng AC-49–AC-64 tại §20–21 là checklist chức năng tối thiểu, cần gắn test evidence và owner trong từng PR; không đánh dấu đạt chỉ bằng đọc tài liệu.

## 19. Phạm vi local, release và tiêu chí hoàn thành

### 19.1 Các mốc nghiệp vụ

| Mốc local | Use case | Người dùng phải làm được |
|---|---|---|
| MVP-1 | UC-01/02, UC-05 tối thiểu, UC-12 | Hỏi FAQ thật có nguồn; mở lại history; retry/cancel/recovery; nguồn rỗng không trả policy bịa |
| MVP-2 | UC-03/04 | Tra Event/Order/Ticket của mình, mở chi tiết, chuyển human support sau consent |
| Organizer | UC-06/07, UC-05/12 đầy đủ | Preview/apply/save draft, xử lý partial schedule; tạo/copy marketing; quản lý nguồn và usage |
| Advanced AI | UC-08–11 | Recommendation đúng consent; sentiment thật; forecast/backtest; pricing preview và apply chỉ khi owner gate đạt |
| P10 | UC-13 | Người đang chat nhận gợi ý riêng, review/edit và chủ động gửi |
| M1 | UC-01–04 trên Mobile | AI Chat và tra vé trên client Mobile, recovery và deep link đúng quyền |

Mỗi mốc phải đạt AC tương ứng qua Gateway local và có evidence. UI fixture/mock chỉ chứng minh UI; provider simulation chỉ chứng minh handling; happy path inference phải có provider thật. Prototype/baseline/no-data phải ghi đúng nhãn; dữ liệu không đủ không được chuyển thành kết quả giả để đạt nghiệm thu.

CI/CD, staging và production deployment không thuộc điều kiện LOCAL_VERIFIED. Tuy nhiên auth, tenant isolation, sanitization, migration, quota, provider policy và kiểm thử vẫn bắt buộc ở local. Dữ liệu local ưu tiên fixture được phép, không sao chép dữ liệu production cá nhân tùy ý. Budget local do operator cấu hình rõ, không hard-code production budget.

### 19.2 Hành vi khi dependency chưa sẵn sàng

- Capabilities trả enabled=false và reasonCode an toàn; FE ẩn/disable thao tác phù hợp, giữ đường đọc history nếu vẫn có quyền. Không hiển thị traceback, internal URL hoặc secret.
- Thiếu delegation: chỉ public approved RAG + Chat context theo server-channel contract API §15.2. Chat vẫn kiểm participant/account/session; chưa có revoke check thì không mở feature có private context.
- Thiếu Ticket read: không bật tra vé; không dùng compatibility service token hoặc đọc QR từ Order rồi gửi model.
- Thiếu consent: chỉ recommendation NON_PERSONALIZED, không đọc purchase history. Thiếu review/snapshot/policy: báo NO_DATA/INSUFFICIENT_DATA/POLICY_REQUIRED tương ứng; không giả history hoặc giá.
- Thiếu Event save idempotency/revision: preview vẫn dùng được; save chỉ bật khi owner/reconciliation contract được kiểm chứng. Thiếu Notification send contract: marketing copy-only, không báo đã gửi.
- Auth/owner outage khi không xác minh được quyền: fail closed cho thao tác phụ thuộc; không đổi sang quyền Admin/service chung. Human chat độc lập tiếp tục nếu dependency riêng vẫn hoạt động.

## 20. UC-13 và Mobile — nghiệm thu bổ sung

### 20.1 P10 — Gợi ý trả lời riêng trong human chat

Actor là participant có quyền reply tại thời điểm request và send (Organizer/Attendee/Vendor nếu policy conversation cho phép). Admin không mặc định đọc hoặc yêu cầu gợi ý cho mọi conversation. AI Chat/Copilot dành cho Vendor vẫn ngoài scope.

Luồng: người dùng chọn message → yêu cầu gợi ý → xem trạng thái xử lý → nhận draft riêng → chỉnh sửa → xem lại context → bấm gửi. Chat kiểm current participant/stage/quota/moderation và commit một human message bằng danh tính người gửi. Không auto-send, không phát draft vào room, không tự đổi conversation type.

Input chỉ gồm history caller được xem, đã tối thiểu hóa/redact; provider-data policy áp dụng cho nội dung hội thoại của các participant, không chỉ người bấm nút. Policy chưa đủ thì feature tắt. V1 chỉ gợi ý text, không thực thi tool write, không đọc attachment/private contact ngoài allowlist.

Suggestion TTL 15 phút; requester rời conversation, bị khóa, context mất quyền hoặc suggestion hết hạn thì không đọc/gửi được. Tin mới làm contextSeq thay đổi: FE hiển thị cần review lại; backend reject send stale cho tới khi người dùng xác nhận context mới. Retry gửi cùng key không tạo message thứ hai. Lỗi generation giữ nguyên human conversation, không phát notification/SLA giả. Failed suggestion có thể tạo request mới sau user action; không tự chạy lại vô hạn.

- **AC-49:** participant B không đọc draft/request của A dù cùng conversation; API/direct ID và polling đều chặn.
- **AC-50:** generate/preview/cancel không tạo human message, unread, notification hoặc SLA; send đã xác nhận mới tạo đúng một message của user.
- **AC-51:** revoked participant, expired suggestion hoặc stale context bị chặn; FE giữ nội dung đã soạn an toàn để review, không tự gửi.
- **AC-52:** send retry/restart không nhân đôi; human quota/moderation/stage không bị bypass bởi đường AI suggestion.

### 20.2 M1 — AI trên Mobile

Phạm vi gồm entry AI Chat theo user/Event, history/send/retry/cancel, citation, Event/Order/Ticket cards, handover preview/consent và các trạng thái unavailable/no-data/quota. Không mở QR bên trong chat; card dẫn đến ví vé chính thức để owner kiểm quyền và lấy QR qua flow hiện có.

Mobile dùng API qua Gateway, không gọi provider hoặc service port. App background/offline dừng polling; foreground/reconnect đồng bộ history/turn bằng ID/seq. Request timeout không đồng nghĩa cancel server. Uncertain send phải đối soát/replay cùng clientMessageId, không tạo ID mới tự động.

Draft/session lưu theo secure storage policy của Mobile; không lưu QR secret, bearer token hoặc private tool result dạng rõ. Đăng xuất/xóa tài khoản xóa cache theo policy; deep link luôn kiểm session và owner API. Push không chứa answer riêng tư/QR và chưa phải dependency bắt buộc của AI v1.

- **AC-53:** app background/foreground, reconnect và process restart không mất accepted answer hoặc gửi trùng; test thiết bị/emulator ghi rõ platform/version.
- **AC-54:** offline/401/429/capability off có UX phục hồi; không loop retry hoặc cancel run chỉ vì HTTP bị abort.
- **AC-55:** citation/deep link kiểm quyền hiện tại; không có QR/private payload trong push/log/local cache không bảo vệ.
- **AC-56:** handover preview/consent/partial-send giữ semantics Web; accessibility và thao tác chạm được kiểm thử trên client Mobile.

M1 có owner/framework/backlog riêng sau Web/tools. Web responsive không đủ để đánh dấu AC-53–56 pass. Nếu chưa triển khai Mobile phải báo M1 NOT_RUN, không coi full Workstream B đã hoàn tất.

## 21. AC bổ sung cho consistency và gate local

- **AC-57 Dispatch/retry:** cùng run/key truyền tải nhiều lần chỉ một job; manual retry có runId mới, cùng turn; tối đa một accepted answer/turn.
- **AC-58 Version:** archive dùng conversation.version, cancel/retry dùng run.version; stale version 409 và FE refresh đúng resource.
- **AC-59 Feedback:** POST cùng key/body replay; đổi body cùng key conflict; sửa vote key mới upsert một record và audit, không tạo vote trùng.
- **AC-60 MVP authorization:** PUBLIC_RAG chỉ public sources và context thuộc user; wrong principal/run/participant/revoked session bị chặn; không fallback personal tools bằng service credential.
- **AC-61 Progress/recovery:** RUNNING event trùng/đảo thứ tự không lùi terminal; reload vẫn thấy turn FAILED/EXPIRED và retry được dù activeAiRun=null.
- **AC-62 Local integration:** happy path provider thật và Gateway local đạt; injected failure có fixture riêng; evidence ghi command/config/commit/test result, không tính mock như nghiệp vụ đã chạy.
- **AC-63 Migration/regression:** fresh DB/upgrade DB có dữ liệu đều đạt; bật/tắt AI không phá human chat/history; restart/outbox replay không tạo duplicate.
- **AC-64 Reporting:** mỗi capability ghi DESIGN_READY/LOCAL_VERIFIED/DEPLOY_READY/DEPLOYED_VERIFIED theo Plan §20; CI/CD chưa làm được báo deferred, không phải local failure, không được báo production ready.

AC-49–52 thuộc P10, AC-53–56 thuộc M1, AC-57–64 thuộc core/local theo dependency. Không yêu cầu Mobile hoặc assisted reply để gọi riêng MVP-1 đã đạt. Full scope phải công bố phần nào pass, blocked, prototype hoặc roadmap. Checklist chứng minh bằng test/evidence, không đánh dấu pass chỉ bằng tài liệu.

### Quyết định P0 — bảo vệ history và quyền hiện tại

Assistant message bị thu hồi quyền nguồn được trả với ID/seq cũ, body/payload null và contentStatus=REDACTED nếu caller vẫn được xem conversation; FE hiển thị nội dung không còn khả dụng. Caller mất quyền conversation không nhận metadata message. Preview/search/cache bị xóa hoặc che ngay; realtime báo FE xóa nội dung đã hiển thị. Redaction không thay execution status run đã hoàn thành. Status/error/retry, delegated grant và ACK theo API Contract phần P0 đã chốt.

Khi reconnect/foreground, FE revalidate các message AI đang hiển thị hoặc được cache trước khi dùng lại; không dựa duy nhất vào sinceSeq để phát hiện redaction. Với cùng message ID, REDACTED thắng response AVAILABLE đến muộn và dữ liệu cache cũ. Khi chưa kiểm lại được quyền/nội dung, không hiển thị lại nội dung cũ. Cần kiểm thử mất socket lúc thu hồi nguồn và response cũ đến sau redaction.
