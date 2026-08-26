package com.prestigeplanner.notification.contract;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationBackfillContractTest {
    @Test
    void backfillUsesJsonbDirectlyAndRunsTransactionalReconciliation() throws Exception {
        String script = Files.readString(Path.of("..", "tools", "phase8-backfill-notifications.ps1"));
        assertThat(script).contains(
                "--set=ON_ERROR_STOP=1",
                "BEGIN;",
                "COMMIT;",
                "data,is_read,read_at,created_at",
                "data JSONB",
                "ON CONFLICT (id) DO UPDATE SET is_read=EXCLUDED.is_read, read_at=EXCLUDED.read_at",
                "SELECT id FROM phase8_notifications EXCEPT SELECT id FROM notifications",
                "SELECT id,is_read,read_at FROM phase8_notifications",
                "SELECT id,data FROM phase8_notification",
                "SELECT id,status,sent_at,sent_count FROM phase8_broadcasts");
        assertThat(script).doesNotContain("NULLIF(data, '')");
    }

    @Test
    void finalReconciliationCannotRunAfterGatewayCutover() throws Exception {
        String script = Files.readString(Path.of("..", "tools", "phase8-backfill-notifications.ps1"));
        assertThat(script).contains("$Mode -eq 'Final' -and -not $LegacyWriterActive");
        assertThat(script).contains("Legacy-writer state sync was enabled");
    }
}
