-- Live agentic coaching progress & step telemetry on recommendation_run.
ALTER TABLE recommendation_run
    ADD COLUMN IF NOT EXISTS progress jsonb;
