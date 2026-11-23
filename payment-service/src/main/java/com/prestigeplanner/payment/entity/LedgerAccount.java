package com.prestigeplanner.payment.entity;

/**
 * The chart of accounts, mirrored by hand from the rows V5 seeds into {@code ledger_accounts}. Typed so
 * that a posting built through {@link com.prestigeplanner.payment.service.JournalService.Posting} cannot
 * name an account that does not exist: a mistyped constant is a compile error at that call site.
 *
 * <p>This stops at the Java boundary. {@code journal_lines.account_code} is a bare VARCHAR with no
 * foreign key to {@code ledger_accounts} (this module forbids foreign keys), so a value written in SQL
 * — a migration, a hand fix — is checked by nothing, and a line naming an unknown account still leaves
 * the entry balanced. The account type (asset, liability, revenue) lives only in the database: nothing
 * in this service branches on it.
 */
public enum LedgerAccount {
    CASH_AT_PROVIDER,
    ESCROW_LIABILITY,
    ORGANIZER_PAYABLE,
    VENDOR_PAYABLE,
    PLATFORM_FEE_REVENUE,
    PAYOUT_CLEARING
}
