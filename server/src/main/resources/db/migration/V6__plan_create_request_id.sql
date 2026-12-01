ALTER TABLE saved_plan ADD COLUMN request_id uuid;
CREATE UNIQUE INDEX saved_plan_create_request ON saved_plan (athlete_id, request_id)
    WHERE request_id IS NOT NULL;
