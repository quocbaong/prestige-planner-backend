CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Deliberately no foreign keys to users/events/orders: notification_db is an
-- independent bounded context and stores only stable identity/snapshot ids.
CREATE TABLE notifications (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    type VARCHAR(40) NOT NULL,
    title VARCHAR(300) NOT NULL,
    body TEXT NOT NULL,
    data JSONB,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    read_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    source_event_id UUID
);
CREATE INDEX idx_notifications_user_created ON notifications(user_id, created_at DESC);
CREATE INDEX idx_notifications_user_unread ON notifications(user_id, is_read);
CREATE UNIQUE INDEX uq_notifications_source_recipient_type
    ON notifications(source_event_id, user_id, type)
    WHERE source_event_id IS NOT NULL;

CREATE TABLE broadcasts (
    id UUID PRIMARY KEY,
    sender_id UUID NOT NULL,
    event_id UUID,
    title VARCHAR(300) NOT NULL,
    message TEXT NOT NULL,
    target_group VARCHAR(50) NOT NULL DEFAULT 'all',
    sent_count INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    scheduled_at TIMESTAMPTZ,
    sent_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_broadcasts_created ON broadcasts(created_at DESC);

CREATE TABLE notification_inbox (
    event_id UUID PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    correlation_id VARCHAR(200) NOT NULL,
    delivery_count INTEGER NOT NULL DEFAULT 1,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE email_deliveries (
    id UUID PRIMARY KEY,
    dedupe_key VARCHAR(200) NOT NULL UNIQUE,
    to_address VARCHAR(320) NOT NULL,
    subject VARCHAR(300) NOT NULL,
    template VARCHAR(80) NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    sent_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_email_deliveries_status ON email_deliveries(status, created_at);
