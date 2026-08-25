package com.prestigeplanner.payment.unit;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentBackfillContractTest {
    @Test
    void migratesAndReconcilesWithdrawalHistory() throws Exception {
        String script = Files.readString(Path.of("../phase7-payment-backfill.ps1"));

        assertThat(script).contains(
                "$withdrawalRows = @(Invoke-Psql $LegacyUrl",
                "FROM withdrawal_requests",
                "CREATE TEMP TABLE stage_withdrawals",
                "INSERT INTO withdrawal_requests",
                "$destinationWithdrawalChecksum = Canonical-Checksum $destinationWithdrawalRows",
                "Withdrawal reconciliation failed: count/checksum mismatch",
                "'withdrawals','legacy-monolith'");
        assertThat(script).contains(
                "WITH defaults(setting_key,default_value)",
                "('api.stripeActive','true')",
                "COALESCE(s.setting_value,d.default_value)",
                "$settingsCount = [long]$settings.Count");
    }

    @Test
    void writesMatchEvidenceOnlyAfterDestinationVerification() throws Exception {
        String script = Files.readString(Path.of("../phase7-payment-backfill.ps1"));
        int verification = script.indexOf("$destinationTransactionChecksum = Canonical-Checksum");
        int matchEvidence = script.indexOf("# MATCH evidence is written only after");

        assertThat(verification).isGreaterThan(0);
        assertThat(matchEvidence).isGreaterThan(verification);
        assertThat(script.substring(0, matchEvidence))
                .contains("'PENDING'")
                .doesNotContain("'MATCH'");
        assertThat(script).contains("BEGIN;", "COMMIT;");
        assertThat(script).contains("$sourceTransactionTotal = ($transactionTotal -join '').Trim()",
                        "'$transactionChecksum','',$sourceTransactionTotal,0,'PENDING'")
                .doesNotContain("($($transactionTotal -join '').Trim())");
    }
}
