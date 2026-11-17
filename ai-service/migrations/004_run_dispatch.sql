ALTER TABLE ai_runs ADD COLUMN context_refs JSONB;
ALTER TABLE ai_runs ADD COLUMN causation_id TEXT;
ALTER TABLE ai_runs ADD COLUMN prompt_config_ref TEXT;
