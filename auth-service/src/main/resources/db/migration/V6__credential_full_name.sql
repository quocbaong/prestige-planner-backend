-- H8: auth-service now signs its tokens without calling user-service, so the fullName claim has to
-- come from a column this service owns. Read-through cache of the profile name: written at
-- registration, refreshed on every login.
--
-- Nullable and deliberately not backfilled. An account that has not logged in since the deploy keeps
-- a null here, and its next login fills it in (see AuthApplicationService.login). Backfilling would
-- mean reading every profile out of user-service during a migration, which is the coupling this
-- change exists to remove.
ALTER TABLE auth_credentials ADD COLUMN full_name VARCHAR(255);
