ALTER TABLE events
    ADD COLUMN IF NOT EXISTS event_format VARCHAR(20) NOT NULL DEFAULT 'OFFLINE',
    ALTER COLUMN venue DROP NOT NULL,
    ALTER COLUMN address DROP NOT NULL,
    ALTER COLUMN city DROP NOT NULL;

UPDATE events
SET event_format = 'ONLINE'
WHERE 'ONLINE' = ANY(tags)
   OR 'VIRTUAL' = ANY(tags)
   OR LOWER(COALESCE(city, '')) = 'online'
   OR LOWER(COALESCE(venue, '')) LIKE '%trực tuyến%'
   OR EXISTS (SELECT 1 FROM event_online_configs c WHERE c.event_id = events.id);

