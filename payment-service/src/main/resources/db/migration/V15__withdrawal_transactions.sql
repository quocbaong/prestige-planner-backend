ALTER TABLE transactions ADD COLUMN withdrawal_id UUID;

CREATE UNIQUE INDEX uq_payment_transactions_withdrawal
    ON transactions (withdrawal_id) WHERE withdrawal_id IS NOT NULL;

-- Reconstruct completed payouts from the withdrawal record. Rejected and pending requests are excluded.
INSERT INTO transactions (id, user_id, organizer_id, withdrawal_id, type, status, amount,
                          payment_method, description, reference, created_at, updated_at)
SELECT w.id, w.organizer_id, w.organizer_id, w.id, 'WITHDRAWAL', 'SUCCESS', w.amount,
       'BANK_TRANSFER', 'Withdrawal to bank account', w.transfer_reference,
       COALESCE(w.paid_at, w.processed_at, w.updated_at, w.created_at),
       COALESCE(w.paid_at, w.processed_at, w.updated_at, w.created_at)
FROM withdrawal_requests w
WHERE w.status = 'COMPLETED'
ON CONFLICT (withdrawal_id) WHERE withdrawal_id IS NOT NULL DO NOTHING;
