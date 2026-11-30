CREATE TABLE ai_copilot_text_quota (
    requester_ref TEXT NOT NULL,
    day DATE NOT NULL,
    generation_id UUID NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ai_copilot_text_quota_requester_day_idx
    ON ai_copilot_text_quota (requester_ref, day);
