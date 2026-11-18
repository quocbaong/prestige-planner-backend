// Shared by list and realtime updates. The outer query must use alias c.
const slaProjection = `(SELECT jsonb_build_object(
  'status', sla.status,
  'first_inquiry_at', sla.first_inquiry_at,
  'deadline_at', sla.deadline_at,
  'first_response_at', sla.first_response_at,
  'response_seconds', sla.response_seconds
) FROM vendor_sla_trackers sla WHERE c.type='HUMAN_CHAT' AND sla.conversation_id=c.id) AS sla_tracker`;

const participantsProjection = `(SELECT COALESCE(jsonb_agg(jsonb_build_object(
  'user_id', member.user_id,
  'role', member.role,
  'display_name', member.display_name,
  'avatar_url', member.avatar_url,
  'participant_badge', member.participant_badge,
  'registration_code', member.registration_code
) ORDER BY member.user_id), '[]'::jsonb)
FROM conversation_participants member
WHERE member.conversation_id=c.id AND member.left_at IS NULL) AS participants,
${slaProjection}`;

module.exports = { participantsProjection, slaProjection };
