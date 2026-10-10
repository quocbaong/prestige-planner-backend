-- The slug is a label derived from the title, not the event's identity: identity is the id.
-- Nothing looks an event up by slug any more (GET /api/v1/events/{id}), so the uniqueness the
-- old lookup key needed is gone - and with it the "first free suffix" renaming that moved an
-- event's public URL on a save that changed nothing.
--
-- The constraint is found rather than named: V1 declared it inline on the column, so its name is
-- PostgreSQL's default, but dropping by that guess with IF EXISTS would silently do nothing if the
-- guess were wrong - leaving the constraint in place and every duplicate-slug write failing later.
DO $$
DECLARE
    slug_constraint text;
BEGIN
    SELECT con.conname
      INTO slug_constraint
      FROM pg_constraint con
      JOIN pg_class rel ON rel.oid = con.conrelid
      JOIN pg_attribute att ON att.attrelid = con.conrelid AND att.attnum = ANY (con.conkey)
     WHERE rel.relname = 'events'
       AND con.contype = 'u'
       AND att.attname = 'slug';

    IF slug_constraint IS NOT NULL THEN
        EXECUTE format('ALTER TABLE events DROP CONSTRAINT %I', slug_constraint);
    END IF;
END $$;
