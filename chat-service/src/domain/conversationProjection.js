// Shared by list and realtime updates. The outer query must use alias c.
const participantsProjection = `(SELECT COALESCE(jsonb_agg(jsonb_build_object(
  'user_id', member.user_id,
  'role', member.role,
  'display_name', member.display_name,
  'avatar_url', member.avatar_url,
  'participant_badge', member.participant_badge,
  'registration_code', member.registration_code
) ORDER BY member.user_id), '[]'::jsonb)
FROM conversation_participants member
WHERE member.conversation_id=c.id AND member.left_at IS NULL) AS participants`;

module.exports = { participantsProjection };
