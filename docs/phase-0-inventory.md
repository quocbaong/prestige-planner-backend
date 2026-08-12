# Prestige Planner — Giai đoạn 0 inventory

Ngày snapshot: 2026-08-12. Phạm vi: monolith hiện tại; chưa tách Maven module/service.

## Quy ước access

- `PUBLIC`: không cần JWT.
- `AUTH`: cần JWT hợp lệ.
- `ORGANIZER`: `ROLE_ORGANIZER`.
- `ATTENDEE`: `ROLE_ATTENDEE`.
- `ADMIN`: `ROLE_ADMIN`.
- `ADMIN_SETTINGS`: hiện giữ nguyên contract success và cho phép ADMIN/ORGANIZER/ATTENDEE.

## Endpoint/controller/DTO/consumer

| Method | Path | Controller | Request → response | Access | FE consumer / destination owner |
|---|---|---|---|---|---|
| POST | `/api/v1/auth/register` | AuthController | RegisterRequest → String | PUBLIC | AuthContext → Auth |
| POST | `/api/v1/auth/login` | AuthController | LoginRequest → AuthResponse | PUBLIC | AuthContext → Auth |
| POST | `/api/v1/auth/refresh` | AuthController | RefreshTokenRequest → AuthResponse | PUBLIC | axios refresh → Auth |
| POST | `/api/v1/auth/logout` | AuthController | principal → String | AUTH | AuthContext → Auth |
| POST | `/api/v1/auth/verify-otp` | AuthController | VerifyOtpRequest → String | PUBLIC | OTP modal → Auth |
| POST | `/api/v1/auth/resend-otp` | AuthController | email query → String | PUBLIC | OTP modal → Auth |
| POST | `/api/v1/auth/forgot-password` | AuthController | email query → String | PUBLIC | ForgotPasswordModal → Auth |
| POST | `/api/v1/auth/verify-reset-otp` | AuthController | VerifyOtpRequest → String | PUBLIC | ForgotPasswordModal → Auth |
| POST | `/api/v1/auth/reset-password` | AuthController | ResetPasswordRequest → String | PUBLIC | ForgotPasswordModal → Auth |
| PUT | `/api/v1/users/profile` | UserController | inline profile request → UserResponse | AUTH | AuthContext → User |
| GET | `/api/v1/events` | PublicEventController | EventFilterRequest/Pageable → Page<EventSummaryResponse> | PUBLIC | Events/Explore → Event |
| GET | `/api/v1/events/featured` | PublicEventController | — → List<EventSummaryResponse> | PUBLIC | Events/Explore → Event |
| GET | `/api/v1/events/upcoming` | PublicEventController | — → List<EventSummaryResponse> | PUBLIC | Event listing → Event |
| GET | `/api/v1/events/{slug}` | PublicEventController | slug → EventDetailResponse | PUBLIC | EventDetail → Event |
| GET | `/api/v1/events/{id}/schedules` | PublicEventController | UUID → List<EventScheduleResponse> | PUBLIC | EventDetail → Event |
| GET | `/api/v1/events/{id}/timeline` | PublicEventController | UUID → List<EventTimelineResponse> | PUBLIC | EventDetail → Event |
| POST | `/api/v1/events/{eventId}/registrations/register` | EventRegistrationController | RegisterEventRequest → RegistrationDetailResponse | ATTENDEE | EventDetail → Order/Ticket |
| POST | `/api/v1/events/{eventId}/registrations/{registrationId}/confirm` | EventRegistrationController | path UUIDs → RegistrationDetailResponse | AUTH (legacy confirm contract) | EventDetail → Order/Payment |
| GET | `/api/v1/attendee/registrations` | AttendeeRegistrationController | principal → List<RegistrationDetailResponse> | ATTENDEE | Attendee dashboard/events/tickets/QR → Order/Ticket |
| GET | `/api/v1/invitations/{token}/accept` | PublicInvitationController | token → InvitationResponse | PUBLIC | InvitationAccept → Event/Notification |
| GET/POST | `/api/v1/organizer/events` | OrganizerController | CreateEventRequest → EventResponse; — → List<EventSummaryResponse> | ORGANIZER | Organizer events → Event |
| GET/PUT/DELETE | `/api/v1/organizer/events/{id}` | OrganizerController | UUID + UpdateEventRequest → EventResponse/void | ORGANIZER | Organizer events → Event |
| PATCH | `/api/v1/organizer/events/{id}/publish` | OrganizerController | PublishEventRequest → EventResponse | ORGANIZER | Organizer events → Event |
| PATCH | `/api/v1/organizer/events/{id}/submit-approval` | OrganizerController | UUID → EventResponse | ORGANIZER | Organizer events → Event |
| PATCH | `/api/v1/organizer/events/{id}/toggle-sales` | OrganizerController | UUID → EventResponse | ORGANIZER | Organizer event → Event/Ticket |
| GET/POST/PUT/DELETE | `/api/v1/organizer/events/{eventId}/ticket-types[/{ticketId}]` | EventTicketTypeController | Create/UpdateTicketTypeRequest → TicketTypeResponse | ORGANIZER | Organizer events → Ticket |
| GET/POST/PUT/DELETE | `/api/v1/organizer/events/{eventId}/schedules[/{scheduleId}]` | EventScheduleController | Create/UpdateScheduleRequest → ScheduleResponse | ORGANIZER | Organizer schedule → Event |
| GET/POST/PUT/DELETE | `/api/v1/organizer/events/{eventId}/timelines[/{timelineId}]` | EventTimelineController | Create/UpdateTimelineRequest → TimelineResponse | ORGANIZER | Organizer timeline → Event |
| GET/POST | `/api/v1/organizer/events/{eventId}/invitations` | InvitationController | CreateInvitationRequest → InvitationResponse[] | ORGANIZER | Organizer attendees → Event/Notification |
| GET/GET detail | `/api/v1/organizer/events/{eventId}/registrations[/{registrationId}]` | OrganizerRegistrationController | UUIDs → RegistrationResponse/Detail | ORGANIZER | Organizer attendees → Order/Ticket |
| GET/POST | `/api/v1/organizer/venues` | VenueController | CreateVenueRequest → VenueResponse | ORGANIZER | Organizer schedule → Event |
| PUT/DELETE | `/api/v1/organizer/venues/{id}` | VenueController | UpdateVenueRequest/UUID → VenueResponse/void | ORGANIZER | Venue service → Event |
| GET | `/api/v1/organizer/dashboard/overview` | DashboardController | date query → DashboardOverviewResponse | ORGANIZER | Organizer dashboard/report → Event/Ticket/Order/Payment |
| GET | `/api/v1/organizer/dashboard/revenue` | DashboardController | groupBy → RevenueEntry[] | ORGANIZER | Organizer dashboard/finance → Payment/Order |
| GET | `/api/v1/organizer/dashboard/attendees` | DashboardController | — → DashboardAttendeesResponse | ORGANIZER | Organizer dashboard → Order/Ticket |
| GET | `/api/v1/organizer/dashboard/checkin-density` | DashboardController | from/to/period → CheckinDensityResponse | ORGANIZER | Analytics → Ticket/Event |
| GET | `/api/v1/organizer/dashboard/audience-segments` | DashboardController | from/to/period → AudienceSegmentResponse[] | ORGANIZER | Analytics → Order/User |
| GET | `/api/v1/organizer/dashboard/conversion-funnel` | DashboardController | from/to/period → ConversionFunnelData | ORGANIZER | Analytics → Event/Ticket/Order |
| GET | `/api/v1/organizer/dashboard/events` | DashboardController | from/to/period → EventPerformanceResponse[] | ORGANIZER | Analytics → Event/Ticket/Order/Payment |
| GET/POST | `/api/v1/organizer/templates` | TemplateController | CreateTemplateRequest → TemplateResponse | ORGANIZER | Report templates → Event |
| GET/POST | `/api/v1/organizer/finance/overview|transactions|withdrawals` | FinanceController | CreateWithdrawalRequest → Finance/Transaction/WithdrawalResponse | ORGANIZER | Organizer finance → Payment |
| GET | `/api/v1/organizer/reports/export|financial` | ReportController | format → binary XLSX/PDF | ORGANIZER | Reports → Event/Ticket/Order/Payment |
| GET/POST | `/api/v1/admin/dashboard|dashboard/export` | AdminController | month/year → DashboardResponse/binary | ADMIN | Admin dashboard → Event/Ticket/Order/Payment |
| GET/POST | `/api/v1/admin/events[/{id}/approve|suspend]`, bulk variants | AdminController | filters/UUIDs → GlobalEventsResponse/void | ADMIN | GlobalEvents → Event/User |
| GET/POST | `/api/v1/admin/broadcast` | AdminController | BroadcastRequest → BroadcastPageResponse/DTO | ADMIN | Broadcast → Notification |
| GET/POST | `/api/v1/admin/feedback[ /action]` | AdminController | action request → FeedbackPageResponse/void | ADMIN | Feedback → Notification/User |
| GET/POST | `/api/v1/admin/settings` | AdminController | SystemSettingsDTO → DTO | ADMIN_SETTINGS | Settings → system_settings |
| GET/POST | `/api/v1/notifications`, `/api/v1/notifications/{id}/read`, `/read-all` | NotificationController | UUID → NotificationDTO | AUTH | headers/dropdown → Notification |
| GET/POST | `/api/v1/attendee/reviews[ /events]` | AttendeeReviewController | ReviewRequest → ReviewResponse[] | ATTENDEE | Review → Event/User |

## Dashboard/report field and query ownership

| Surface | Field/query/export | Current source/query | Destination owner |
|---|---|---|---|
| Organizer overview | total events, event list/status/date | `events` scoped by `organizer_id` | Event |
| Organizer overview | sold/attendees, check-in | `ticket_types.sold_quantity`, `registrations`, `tickets.checked_in_at` | Ticket + Order |
| Organizer overview/revenue | revenue, average order, revenue series | confirmed registrations and successful `transactions` | Payment (transaction), Order (order status) |
| Audience | segment/rating/attendee counts | `users`, profiles, registrations, reviews | User + Order + Event |
| Conversion funnel | reach/interested/checkout/completed | event/ticket/registration counts; reach/interested fallback is current implementation data | Event + Ticket + Order; remove fallback only in later behavior-preserving migration |
| Check-in density | time bucket and count | `tickets.checked_in_at` joined through registrations/events | Ticket |
| Admin dashboard | totalRevenue/monthlyRevenue | successful `transactions` type `TICKET_SALE` | Payment |
| Admin dashboard | totalEvents/category | `events` | Event |
| Admin dashboard | totalAttendees | `users` role ATTENDEE | User |
| Admin/global events | current/max attendees, organizer role/status | events, ticket types, invitations, users, organizer_profiles | Event + Ticket + User |
| Organizer report export | event rows, registrations, tickets, transactions | ReportService joins Event/Order/Ticket/Payment | Event/Ticket/Order/Payment |
| Financial export | overview, transactions, withdrawals | FinanceService/ReportService | Payment |

## system_settings inventory

| Namespace/key | Current value type | Current writer/reader | Destination owner |
|---|---|---|---|
| `finance.currency` | string | AdminServiceImpl settings get/save | Payment |
| `finance.commissionRate` | decimal string | AdminServiceImpl settings get/save | Payment |
| `finance.subscriptionPlan` | string | AdminServiceImpl settings get/save | Payment/platform billing policy |
| `api.stripeActive` | boolean string | AdminServiceImpl settings save | Payment adapter (mock remains in Phase 0) |
| `api.sendGridActive` | boolean string | AdminServiceImpl settings save | Notification/email adapter |
| `security.twoFactorEnabled` | boolean string | AdminServiceImpl settings save | Auth |
| `security.sessionTimeout` | duration/minutes string | AdminServiceImpl settings get/save | Auth |
| `security.minPasswordLength` | display/policy string | AdminServiceImpl settings get/save | Auth |
| `branding.primaryColor` | CSS color string | AdminServiceImpl settings get/save | User/platform configuration until a dedicated Branding owner exists |
| `branding.fontFamily` | string | AdminServiceImpl settings get/save | User/platform configuration until a dedicated Branding owner exists |
| `branding.logoUrl` | URL string | AdminServiceImpl settings get/save | User/platform configuration until a dedicated Branding owner exists |

The current application reads and writes the 11 keys above. The table has no namespace column; namespace is encoded in `setting_key`. Before monolith retirement, every key must be backfilled to its named owner and no shared `system_settings` writer may remain.

## Async, listener and adapters

- `EmailServiceImpl`: `@Async` SMTP/Thymeleaf email; templates: verification, OTP, reset, invitation, ticket confirmation, withdrawal result.
- `EmailEventListener`: `@TransactionalEventListener(AFTER_COMMIT)` for registration confirmation and withdrawal processing.
- `NotificationEventListener`: synchronous `@EventListener` for domain events.
- `AsyncConfig`: executor boundary; cache uses Redis.
- `MockPaymentStrategy` behind `PaymentStrategy`: mock payment only; no real gateway in Phase 0.
- `QrCodeService`: static QR image/token adapter; no dynamic QR in Phase 0.
- No `@Scheduled` task was found in `src/main/java`.

## Schema/FK/index boundary snapshot

Migrations V1–V20 are retained unchanged. Main tables: users/profiles, refresh_tokens, events, ticket_types, registrations, tickets, qr_codes, transactions, withdrawal_requests, schedules, timelines, reviews, notifications, broadcasts, feedbacks, invitations, event_templates, system_settings, venues. Cross-domain FKs include event→user, ticket→registration/ticket_type, registration→event/user, transaction→user/event/registration, withdrawal→user, and notification→user. Indexes are defined in the V1–V11 migrations for owner/status/date/foreign-key lookups; V18–V20 add approval/sales state and seed cleanup.

## Mobile

`prestige-planner-mobile` currently contains no implementation or API consumer files. It is not changed in Phase 0.
