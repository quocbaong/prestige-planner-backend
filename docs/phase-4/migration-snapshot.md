# Phase 4 migration snapshot

Owned by Auth: `auth_credentials`, `refresh_sessions`, `login_audit`, `auth_outbox`, `auth_signing_keys`.

Owned by User: `user_profiles`, `organizer_profiles`, `attendee_profiles`, `feedbacks`, `user_inbox`.

There are no cross-database foreign keys. All identity references remain the original UUID `userId`. `feedbacks.user_id` is a scalar UUID local reference during the temporary Support ownership period. Password hashes and refresh tokens never enter `user_db`; profiles and feedback never enter `auth_db`.

The repeatable snapshot/delta utility records source count, destination count and ordered row checksum in each destination's `migration_checkpoint`. Cutover is prohibited on any `MISMATCH`.
