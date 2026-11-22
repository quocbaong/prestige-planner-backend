-- Vendor (service partner on the marketplace) becomes a real role. Nobody can register as one:
-- an admin promotes an ATTENDEE account through PATCH /api/v1/admin/users/{id}/role.
ALTER TABLE auth_credentials DROP CONSTRAINT IF EXISTS auth_credentials_role_check;
ALTER TABLE auth_credentials ADD CONSTRAINT auth_credentials_role_check
    CHECK (role IN ('ADMIN', 'ORGANIZER', 'ATTENDEE', 'VENDOR'));
