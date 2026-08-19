CREATE TABLE user_profiles (
  user_id UUID PRIMARY KEY, email VARCHAR(255) NOT NULL UNIQUE,
  role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','ORGANIZER','ATTENDEE')),
  is_verified BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE organizer_profiles (
  id UUID PRIMARY KEY, user_id UUID NOT NULL UNIQUE, company_name VARCHAR(200), phone VARCHAR(20),
  bio TEXT, website VARCHAR(500), logo_url VARCHAR(1000), bank_account VARCHAR(30), bank_name VARCHAR(100),
  bank_owner VARCHAR(200), is_verified BOOLEAN NOT NULL DEFAULT FALSE,
  total_revenue NUMERIC(19,2) NOT NULL DEFAULT 0, available_balance NUMERIC(19,2) NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE attendee_profiles (
  id UUID PRIMARY KEY, user_id UUID NOT NULL UNIQUE, display_name VARCHAR(200), phone VARCHAR(20),
  avatar_url VARCHAR(1000), date_of_birth DATE, address TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE feedbacks (
  id UUID PRIMARY KEY, user_id UUID, subject VARCHAR(300) NOT NULL, message TEXT NOT NULL,
  category VARCHAR(50) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'PENDING', admin_reply TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), resolved_at TIMESTAMPTZ, updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_user_feedback_status ON feedbacks(status);
CREATE TABLE user_inbox (
  event_id UUID PRIMARY KEY, event_type VARCHAR(80) NOT NULL, received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  delivery_count INTEGER NOT NULL DEFAULT 1
);
