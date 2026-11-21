-- Fields the profile forms already edit and reported as saved while the update dropped them.
-- No backfill: nothing was ever stored, so every existing row starts empty.
ALTER TABLE organizer_profiles
    ADD COLUMN tax_code VARCHAR(20),
    ADD COLUMN representative VARCHAR(200),
    ADD COLUMN category VARCHAR(200);

-- attendee_profiles is the personal profile of every non-organizer account, ADMIN included, so the
-- admin-only department lives here too. date_of_birth already exists (V1); organizer_profiles.bio
-- already exists too (V1), so only the attendee side gains one.
ALTER TABLE attendee_profiles
    ADD COLUMN gender VARCHAR(20),
    ADD COLUMN interests TEXT,
    ADD COLUMN department VARCHAR(200),
    ADD COLUMN bio TEXT;
