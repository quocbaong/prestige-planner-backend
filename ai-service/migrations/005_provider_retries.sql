ALTER TABLE ai_jobs ADD COLUMN provider_retries integer NOT NULL DEFAULT 0 CHECK (provider_retries >= 0);
