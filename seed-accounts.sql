-- ==============================================================================
-- Seed Script: 4 Accounts for 4 Roles (ADMIN, ORGANIZER, ATTENDEE, VENDOR)
-- ==============================================================================

-- 1. Ensure role constraints allow 'VENDOR'
\connect auth_db auth_owner;
ALTER TABLE auth_credentials DROP CONSTRAINT IF EXISTS auth_credentials_role_check;
ALTER TABLE auth_credentials ADD CONSTRAINT auth_credentials_role_check CHECK (role IN ('ADMIN', 'ORGANIZER', 'ATTENDEE', 'VENDOR'));

-- Insert Credentials into auth_db
-- Password hash corresponds to user's registered password / BCrypt standard
INSERT INTO auth_credentials (user_id, email, password_hash, role, is_verified, is_active)
VALUES
  ('11111111-1111-1111-1111-111111111111', 'admin@prestigeplanner.com', '$2a$10$.9NcAm8qKVMkMUQcoetTF.ePYSCrCDilfLFQone.SH1X2/sFGvD5u', 'ADMIN', true, true),
  ('22222222-2222-2222-2222-222222222222', 'organizer@prestigeplanner.com', '$2a$10$.9NcAm8qKVMkMUQcoetTF.ePYSCrCDilfLFQone.SH1X2/sFGvD5u', 'ORGANIZER', true, true),
  ('33333333-3333-3333-3333-333333333333', 'attendee@prestigeplanner.com', '$2a$10$.9NcAm8qKVMkMUQcoetTF.ePYSCrCDilfLFQone.SH1X2/sFGvD5u', 'ATTENDEE', true, true),
  ('44444444-4444-4444-4444-444444444444', 'vendor@prestigeplanner.com', '$2a$10$.9NcAm8qKVMkMUQcoetTF.ePYSCrCDilfLFQone.SH1X2/sFGvD5u', 'VENDOR', true, true)
ON CONFLICT (email) DO UPDATE SET
  role = EXCLUDED.role,
  is_verified = true,
  is_active = true;

-- 2. Ensure user_db constraints and insert profiles
\connect user_db user_owner;
ALTER TABLE user_profiles DROP CONSTRAINT IF EXISTS user_profiles_role_check;
ALTER TABLE user_profiles ADD CONSTRAINT user_profiles_role_check CHECK (role IN ('ADMIN', 'ORGANIZER', 'ATTENDEE', 'VENDOR'));

INSERT INTO user_profiles (user_id, email, role, is_verified)
VALUES
  ('11111111-1111-1111-1111-111111111111', 'admin@prestigeplanner.com', 'ADMIN', true),
  ('22222222-2222-2222-2222-222222222222', 'organizer@prestigeplanner.com', 'ORGANIZER', true),
  ('33333333-3333-3333-3333-333333333333', 'attendee@prestigeplanner.com', 'ATTENDEE', true),
  ('44444444-4444-4444-4444-444444444444', 'vendor@prestigeplanner.com', 'VENDOR', true)
ON CONFLICT (user_id) DO UPDATE SET
  role = EXCLUDED.role,
  is_verified = true;

-- Organizer Profile
INSERT INTO organizer_profiles (id, user_id, company_name, phone, bio, website, is_verified)
VALUES
  ('22222222-0000-0000-0000-000000000002', '22222222-2222-2222-2222-222222222222', 'Prestige Events JSC', '0901234567', U&'Chuy\00EAn t\1ED5 ch\1EE9c h\1ED9i ngh\1ECB v\00E0 s\1EF1 ki\1EC7n cao c\1EA5p', 'https://prestigeplanner.vn', true)
ON CONFLICT (user_id) DO UPDATE SET
  company_name = EXCLUDED.company_name;

-- Attendee Profile
INSERT INTO attendee_profiles (id, user_id, display_name, phone, address)
VALUES
  ('11111111-0000-0000-0000-000000000001', '11111111-1111-1111-1111-111111111111', U&'Qu\1EA3n Tr\1ECB Vi\00EAn H\1EC7 Th\1ED1ng', '0900000001', U&'H\00E0 N\1ED9i, Vi\1EC7t Nam'),
  ('33333333-0000-0000-0000-000000000003', '33333333-3333-3333-3333-333333333333', U&'Kh\00E1ch H\00E0ng Tham Gia', '0903333333', U&'TP. H\1ED3 Ch\00ED Minh, Vi\1EC7t Nam'),
  ('44444444-0000-0000-0000-000000000004', '44444444-4444-4444-4444-444444444444', U&'\0110\1ED1i T\00E1c Cung C\1EA5p Vendor', '0904444444', U&'\0110\00E0 N\1EB5ng, Vi\1EC7t Nam')
ON CONFLICT (user_id) DO UPDATE SET
  display_name = EXCLUDED.display_name;
