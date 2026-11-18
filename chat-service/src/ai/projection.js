function runProjection(row) {
  return { id: row.id, turnId: row.turn_id, attempt: row.attempt, status: row.execution_status,
    deliveryStatus: row.delivery_status, retryOfRunId: row.retry_of_run_id ?? null, errorCode: row.error_code ?? null,
    retryable: row.retryable ?? null, deadlineAt: row.deadline_at, messageId: row.message_id ?? null,
    version: row.version, createdAt: row.created_at, updatedAt: row.updated_at };
}
// Socket ai:status payload (ai-service/contracts/ai-status.schema.json). errorCode/retryable are optional and
// must be omitted, never null, while the run has no error.
function aiStatusEvent(conversationId, run) {
  const event = { conversationId, turnId: run.turnId, runId: run.id, attempt: run.attempt, status: run.status,
    deliveryStatus: run.deliveryStatus, version: run.version, updatedAt: run.updatedAt };
  if (run.errorCode != null) event.errorCode = run.errorCode;
  if (run.retryable != null) event.retryable = run.retryable;
  return event;
}
module.exports = { runProjection, aiStatusEvent };
