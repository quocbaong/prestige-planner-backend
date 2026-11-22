-- Mirrors auth-service V8: a VENDOR keeps its attendee_profiles row as its personal profile.
ALTER TABLE user_profiles DROP CONSTRAINT IF EXISTS user_profiles_role_check;
ALTER TABLE user_profiles ADD CONSTRAINT user_profiles_role_check
    CHECK (role IN ('ADMIN', 'ORGANIZER', 'ATTENDEE', 'VENDOR'));
