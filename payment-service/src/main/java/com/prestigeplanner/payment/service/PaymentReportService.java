package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Owns the existing finance export contract; this is not a new settlement/reporting product. */
@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentReportService {
    private final PaymentFinanceService finance;

    public PaymentReportService(PaymentFinanceService finance) {
        this.finance = finance;
    }

    public ReportArtifact exportFinancialReport(UUID organizerId, String requestedFormat) {
        FinanceOverviewResponse overview = finance.overview(organizerId);
        List<TransactionResponse> transactions = finance.transactions(organizerId);
        List<WithdrawalResponse> withdrawals = finance.withdrawals(organizerId);
        if ("pdf".equalsIgnoreCase(requestedFormat)) {
            return new ReportArtifact("financial-report.pdf", MediaType.APPLICATION_PDF, pdf(overview, transactions, withdrawals));
        }
        return new ReportArtifact("financial-report.xlsx",
                MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                excel(overview, transactions, withdrawals));
    }

    public ReportArtifact exportAdminFinanceReport() {
        StringBuilder csv = new StringBuilder("id,eventId,amount,fee,type,status,createdAt\n");
        finance.allTransactions().forEach(t -> csv.append(csv(t.getId())).append(',')
                .append(csv(t.getEventId())).append(',').append(csv(t.getAmount())).append(',')
                .append(csv(t.getFee())).append(',').append(csv(t.getType())).append(',')
                .append(csv(t.getStatus())).append(',').append(csv(t.getCreatedAt())).append('\n'));
        return new ReportArtifact("admin-finance-report.csv", MediaType.parseMediaType("text/csv; charset=UTF-8"),
                csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private byte[] excel(FinanceOverviewResponse overview, List<TransactionResponse> transactions,
                         List<WithdrawalResponse> withdrawals) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            CellStyle header = workbook.createCellStyle();
            var font = workbook.createFont();
            font.setBold(true);
            header.setFont(font);

            Sheet summary = workbook.createSheet("Overview");
            row(summary, 0, header, "Metric", "Value");
            row(summary, 1, null, "Total Revenue", value(overview.getTotalRevenue()));
            row(summary, 2, null, "Platform Fee", value(overview.getPlatformFee()));
            row(summary, 3, null, "Refund", value(overview.getRefund()));
            row(summary, 4, null, "Net Revenue", value(overview.getNetRevenue()));
            row(summary, 5, null, "Available Balance", value(overview.getAvailableBalance()));

            Sheet transactionSheet = workbook.createSheet("Transactions");
            row(transactionSheet, 0, header, "Type", "Amount", "Fee", "Status", "Payment Method", "Date");
            int index = 1;
            for (TransactionResponse transaction : transactions) {
                row(transactionSheet, index++, null, transaction.getType(), value(transaction.getAmount()),
                        value(transaction.getFee()), transaction.getStatus(), transaction.getPaymentMethod(),
                        value(transaction.getCreatedAt()));
            }

            Sheet withdrawalSheet = workbook.createSheet("Withdrawals");
            row(withdrawalSheet, 0, header, "Amount", "Bank", "Account", "Status", "Date");
            index = 1;
            for (WithdrawalResponse withdrawal : withdrawals) {
                row(withdrawalSheet, index++, null, value(withdrawal.getAmount()), withdrawal.getBankName(),
                        withdrawal.getBankAccount(), withdrawal.getStatus(), value(withdrawal.getCreatedAt()));
            }
            workbook.write(output);
            return output.toByteArray();
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to generate financial Excel report", exception);
        }
    }

    private static void row(Sheet sheet, int index, CellStyle style, Object... values) {
        Row row = sheet.createRow(index);
        for (int i = 0; i < values.length; i++) {
            var cell = row.createCell(i);
            cell.setCellValue(values[i] == null ? "" : String.valueOf(values[i]));
            if (style != null) cell.setCellStyle(style);
        }
    }

    private byte[] pdf(FinanceOverviewResponse overview, List<TransactionResponse> transactions,
                       List<WithdrawalResponse> withdrawals) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A4);
            PdfWriter.getInstance(document, output);
            document.open();
            Font title = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18);
            Font header = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10);
            Font body = FontFactory.getFont(FontFactory.HELVETICA, 9);
            document.add(new Paragraph("Financial Report", title));
            document.add(new Paragraph("Generated: " + Instant.now(), body));
            document.add(new Paragraph("Overview", header));
            PdfPTable summary = new PdfPTable(2);
            addHeader(summary, header, "Metric", "Value");
            add(summary, body, "Total Revenue", value(overview.getTotalRevenue()));
            add(summary, body, "Platform Fee", value(overview.getPlatformFee()));
            add(summary, body, "Refund", value(overview.getRefund()));
            add(summary, body, "Net Revenue", value(overview.getNetRevenue()));
            add(summary, body, "Available Balance", value(overview.getAvailableBalance()));
            document.add(summary);
            document.add(new Paragraph("Transactions", header));
            PdfPTable transactionTable = new PdfPTable(4);
            addHeader(transactionTable, header, "Type", "Amount", "Fee", "Status");
            for (TransactionResponse transaction : transactions) {
                add(transactionTable, body, transaction.getType(), value(transaction.getAmount()),
                        value(transaction.getFee()), transaction.getStatus());
            }
            document.add(transactionTable);
            document.add(new Paragraph("Withdrawals", header));
            PdfPTable withdrawalTable = new PdfPTable(4);
            addHeader(withdrawalTable, header, "Amount", "Bank", "Account", "Status");
            for (WithdrawalResponse withdrawal : withdrawals) {
                add(withdrawalTable, body, value(withdrawal.getAmount()), withdrawal.getBankName(),
                        withdrawal.getBankAccount(), withdrawal.getStatus());
            }
            document.add(withdrawalTable);
            document.close();
            return output.toByteArray();
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to generate financial PDF report", exception);
        }
    }

    private static void addHeader(PdfPTable table, Font font, String... values) {
        for (String value : values) table.addCell(new Phrase(value, font));
    }

    private static void add(PdfPTable table, Font font, Object... values) {
        for (Object value : values) table.addCell(new Phrase(value(value), font));
    }

    private static String value(Object value) { return value == null ? "" : String.valueOf(value); }
    private static String csv(Object value) {
        String text = value(value);
        return text.contains(",") || text.contains("\n") || text.contains("\"")
                ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }

    public record ReportArtifact(String filename, MediaType mediaType, byte[] body) {}
}
