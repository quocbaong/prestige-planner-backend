package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.PaymentReportService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PaymentReportServiceTest {
    @Test
    void keepsLegacyExcelAndPdfArtifacts() {
        PaymentFinanceService finance = mock(PaymentFinanceService.class);
        UUID organizer = UUID.randomUUID();
        when(finance.overview(organizer)).thenReturn(FinanceOverviewResponse.builder()
                .totalRevenue(new BigDecimal("1000.00")).platformFee(BigDecimal.ZERO)
                .refund(BigDecimal.ZERO).netRevenue(new BigDecimal("1000.00"))
                .availableBalance(new BigDecimal("1000.00")).pendingWithdrawals(BigDecimal.ZERO).build());
        when(finance.transactions(organizer)).thenReturn(List.of());
        when(finance.withdrawals(organizer)).thenReturn(List.of());

        PaymentReportService reports = new PaymentReportService(finance);
        var excel = reports.exportFinancialReport(organizer, "excel");
        var pdf = reports.exportFinancialReport(organizer, "pdf");

        assertThat(excel.filename()).isEqualTo("financial-report.xlsx");
        assertThat(excel.mediaType().toString()).contains("spreadsheetml.sheet");
        assertThat(excel.body()).startsWith(new byte[]{'P', 'K'});
        assertThat(pdf.filename()).isEqualTo("financial-report.pdf");
        assertThat(pdf.mediaType().toString()).isEqualTo("application/pdf");
        assertThat(new String(pdf.body(), 0, 4)).isEqualTo("%PDF");
    }
}
