# Phase 0 API response samples

Samples are contract-shaped and redact tokens/PII. They are intended for diff review, not as new response contracts.

## Successful login

```json
{"accessToken":"<redacted>","refreshToken":"<redacted>","tokenType":"Bearer","user":{"id":"00000000-0000-0000-0000-000000000001","email":"organizer@example.test","role":"ORGANIZER"}}
```

## Successful event list

```json
{"content":[{"id":"00000000-0000-0000-0000-000000000010","title":"Example event","slug":"example-event","status":"PUBLISHED"}],"pageable":{"pageNumber":0,"pageSize":12},"totalElements":1,"totalPages":1}
```

## Phase 0 error contract

```json
{"code":"ACCESS_DENIED","message":"You do not have permission to access this resource","correlationId":"00000000-0000-0000-0000-000000000099","details":{}}
```

Success payloads are intentionally unchanged; error bodies are normalized with the required minimum fields.
