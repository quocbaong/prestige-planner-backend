package com.prestigeplanner.marketplace.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.prestigeplanner.marketplace.entity.BookingContract;
import com.prestigeplanner.marketplace.entity.BookingSiteSurvey;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.repository.BookingContractRepository;
import com.prestigeplanner.marketplace.repository.BookingSiteSurveyRepository;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class BookingComplianceService {

    private static final DateTimeFormatter VN_TIME_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    private final ServiceBookingRepository bookings;
    private final BookingSiteSurveyRepository surveys;
    private final BookingContractRepository contracts;
    private final ServicePackageRepository servicePackages;

    public BookingComplianceService(
            ServiceBookingRepository bookings,
            BookingSiteSurveyRepository surveys,
            BookingContractRepository contracts,
            ServicePackageRepository servicePackages
    ) {
        this.bookings = bookings;
        this.surveys = surveys;
        this.contracts = contracts;
        this.servicePackages = servicePackages;
    }

    @Transactional(readOnly = true)
    public BookingSiteSurvey getSurvey(String bookingId, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        return surveys.findById(bookingId).orElseGet(() -> BookingSiteSurvey.builder()
                .bookingId(booking.getId())
                .requiresSurvey(true)
                .surveyStatus(booking.getSurveyStatus() != null ? booking.getSurveyStatus() : "PENDING")
                .build());
    }

    @Transactional
    public BookingSiteSurvey submitSurvey(String bookingId, Map<String, Object> body, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        requireRole(jwt, "ORGANIZER", booking.getOrganizerId(), "Chỉ nhà tổ chức sở hữu đơn mới được gửi phiếu khảo sát");
        if (!"ACCEPTED".equals(booking.getStatus()) && !"REQUESTED".equals(booking.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chỉ có thể cập nhật phiếu khảo sát trước khi thanh toán cọc");
        }

        boolean requiresSurvey = body.get("requiresSurvey") == null || Boolean.parseBoolean(String.valueOf(body.get("requiresSurvey")));
        BookingSiteSurvey survey = surveys.findById(bookingId).orElseGet(() ->
                BookingSiteSurvey.builder().bookingId(bookingId).build());

        survey.setRequiresSurvey(requiresSurvey);
        survey.setVenueType(text(body.get("venueType")));
        survey.setDimensions(text(body.get("dimensions")));
        survey.setPowerSupply(text(body.get("powerSupply")));
        survey.setAccessLogistics(text(body.get("accessLogistics")));
        survey.setSetupTime(text(body.get("setupTime")));
        survey.setTeardownTime(text(body.get("teardownTime")));
        survey.setTechnicalNotes(text(body.get("technicalNotes")));
        survey.setEvidenceImages(text(body.get("evidenceImages")));
        survey.setSubmittedBy(jwt.getClaimAsString("userId"));
        survey.setSubmittedAt(Instant.now());
        survey.setUpdatedAt(Instant.now());

        if (!requiresSurvey) {
            survey.setSurveyStatus("SKIPPED");
            survey.setConfirmedAt(Instant.now());
        } else {
            survey.setSurveyStatus("SUBMITTED");
        }

        BookingSiteSurvey saved = surveys.save(survey);
        booking.setSurveyStatus(saved.getSurveyStatus());
        bookings.save(booking);
        return saved;
    }

    @Transactional
    public BookingSiteSurvey reviewSurvey(String bookingId, boolean approved, String vendorNote, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        requireRole(jwt, "VENDOR", booking.getVendorId(), "Chỉ đối tác cung cấp dịch vụ mới được xác nhận khảo sát");
        if (!"ACCEPTED".equals(booking.getStatus()) && !"REQUESTED".equals(booking.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ không ở trạng thái thương thảo/khảo sát");
        }

        BookingSiteSurvey survey = surveys.findById(bookingId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nhà tổ chức chưa gửi phiếu khảo sát mặt bằng"));

        if (!approved && (vendorNote == null || vendorNote.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng nhập lý do/yêu cầu bổ sung khi từ chối khảo sát");
        }

        survey.setVendorNote(vendorNote != null ? vendorNote.trim() : null);
        survey.setUpdatedAt(Instant.now());
        if (approved) {
            survey.setSurveyStatus("CONFIRMED");
            survey.setConfirmedBy(jwt.getClaimAsString("userId"));
            survey.setConfirmedAt(Instant.now());
        } else {
            survey.setSurveyStatus("REVISION_NEEDED");
        }

        BookingSiteSurvey saved = surveys.save(survey);
        booking.setSurveyStatus(saved.getSurveyStatus());
        bookings.save(booking);
        return saved;
    }

    @Transactional
    public BookingContract getOrInitContract(String bookingId, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        return contracts.findById(bookingId).orElseGet(() -> buildDefaultContract(booking));
    }

    @Transactional
    public BookingContract signContract(String bookingId, Map<String, Object> body, String clientIp, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        if (!"ACCEPTED".equals(booking.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chỉ có thể ký hợp đồng khi đơn đã được tiếp nhận (ACCEPTED)");
        }
        String surveyStatus = booking.getSurveyStatus();
        if (surveyStatus != null && !"CONFIRMED".equals(surveyStatus) && !"SKIPPED".equals(surveyStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cần hoàn tất xác nhận Phiếu khảo sát mặt bằng trước khi ký Hợp đồng điện tử");
        }

        BookingContract contract = contracts.findById(bookingId).orElseGet(() -> buildDefaultContract(booking));
        String role = jwt.getClaimAsString("role");
        String userId = jwt.getClaimAsString("userId");
        String signerName = text(body != null ? body.get("signerName") : null);
        String signatureData = text(body != null ? body.get("signatureData") : null);

        if ("ORGANIZER".equals(role)) {
            if (!Objects.equals(userId, booking.getOrganizerId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không có quyền ký hợp đồng này");
            }
            contract.setOrganizerSigned(true);
            contract.setOrganizerSignedBy(signerName != null ? signerName : booking.getOrganizerName());
            contract.setOrganizerSignedAt(Instant.now());
            contract.setOrganizerSignature(signatureData != null ? signatureData : contract.getOrganizerSignedBy());
            contract.setOrganizerIp(clientIp);
        } else if ("VENDOR".equals(role)) {
            if (!Objects.equals(userId, booking.getVendorId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Không có quyền ký hợp đồng này");
            }
            contract.setVendorSigned(true);
            contract.setVendorSignedBy(signerName != null ? signerName : booking.getVendorName());
            contract.setVendorSignedAt(Instant.now());
            contract.setVendorSignature(signatureData != null ? signatureData : contract.getVendorSignedBy());
            contract.setVendorIp(clientIp);
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ Nhà tổ chức hoặc Đối tác mới được ký hợp đồng");
        }

        contract.setUpdatedAt(Instant.now());
        if (Boolean.TRUE.equals(contract.getOrganizerSigned()) && Boolean.TRUE.equals(contract.getVendorSigned())) {
            contract.setContractStatus("SIGNED");
            contract.setContractHash(computeContractHash(contract));
        } else {
            contract.setContractStatus("PARTIALLY_SIGNED");
        }

        BookingContract saved = contracts.save(contract);
        booking.setContractStatus(saved.getContractStatus());
        bookings.save(booking);
        return saved;
    }

    @Transactional(readOnly = true)
    public byte[] renderContractPdf(String bookingId, Jwt jwt) {
        ServiceBooking booking = authorizedBooking(bookingId, jwt);
        BookingContract contract = contracts.findById(bookingId).orElseGet(() -> buildDefaultContract(booking));
        BookingSiteSurvey survey = surveys.findById(bookingId).orElse(null);

        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 42, 42, 42, 42);
            PdfWriter.getInstance(doc, out);
            doc.open();

            BaseFont regularBase = loadFont("fonts/BeVietnamPro-Medium.ttf", BaseFont.HELVETICA);
            BaseFont boldBase = loadFont("fonts/BeVietnamPro-ExtraBold.ttf", BaseFont.HELVETICA_BOLD);

            Font titleFont = new Font(boldBase, 15, Font.NORMAL, new Color(30, 41, 59));
            Font subtitleFont = new Font(regularBase, 9.5f, Font.NORMAL, new Color(100, 116, 139));
            Font sectionFont = new Font(boldBase, 11, Font.NORMAL, new Color(79, 70, 229));
            Font labelFont = new Font(boldBase, 9.5f, Font.NORMAL, new Color(51, 65, 85));
            Font bodyFont = new Font(regularBase, 9.5f, Font.NORMAL, new Color(51, 65, 85));

            Paragraph header = new Paragraph("HỢP ĐỒNG CUNG ỨNG DỊCH VỤ SỰ KIỆN ĐIỆN TỬ", titleFont);
            header.setAlignment(Element.ALIGN_CENTER);
            doc.add(header);

            Paragraph sub = new Paragraph(
                    "Số hợp đồng: " + contract.getContractNumber() + "  |  Trạng thái: " + contractStatusLabel(contract.getContractStatus()),
                    subtitleFont
            );
            sub.setAlignment(Element.ALIGN_CENTER);
            sub.setSpacingAfter(14f);
            doc.add(sub);

            doc.add(sectionTitle("I. THÔNG TIN CÁC BÊN THAM GIA", sectionFont));
            PdfPTable partiesTable = new PdfPTable(2);
            partiesTable.setWidthPercentage(100);
            partiesTable.setSpacingAfter(10f);
            partiesTable.addCell(infoCell("BÊN A (NHÀ TỔ CHỨC)",
                    nvl(booking.getOrganizerName()) + "\nEmail: " + nvl(booking.getOrganizerEmail()) + "\nSĐT: " + nvl(booking.getOrganizerPhone()),
                    labelFont, bodyFont));
            partiesTable.addCell(infoCell("BÊN B (ĐỐI TÁC DỊCH VỤ)",
                    nvl(booking.getVendorName()) + "\nEmail: " + nvl(booking.getVendorEmail()) + "\nSĐT: " + nvl(booking.getVendorPhone()),
                    labelFont, bodyFont));
            doc.add(partiesTable);

            doc.add(sectionTitle("II. NỘI DUNG DỊCH VỤ & GIÁ TRỊ HỢP ĐỒNG", sectionFont));
            doc.add(new Paragraph("Sự kiện: " + nvl(booking.getEventName()) + " — Địa điểm: " + nvl(booking.getEventLocation()), bodyFont));
            doc.add(new Paragraph("Gói dịch vụ: " + nvl(booking.getServiceName()), bodyFont));
            doc.add(new Paragraph("Phạm vi công việc: " + nvl(contract.getScopeOfWork()), bodyFont));
            Paragraph finance = new Paragraph(
                    "Tổng giá trị hợp đồng: " + formatVnd(contract.getQuotedPrice())
                            + "   |   Tiền cọc ký quỹ: " + formatVnd(contract.getDepositAmount())
                            + "   |   Phần còn lại sau nghiệm thu: " + formatVnd(contract.getRemainderAmount()),
                    labelFont
            );
            finance.setSpacingBefore(4f);
            finance.setSpacingAfter(10f);
            doc.add(finance);

            if (survey != null) {
                doc.add(sectionTitle("III. ĐIỀU KIỆN KỸ THUẬT & KHẢO SÁT MẶT BẰNG", sectionFont));
                if ("SKIPPED".equals(survey.getSurveyStatus())) {
                    doc.add(new Paragraph("Trạng thái: Không yêu cầu khảo sát mặt bằng riêng cho gói dịch vụ này.", bodyFont));
                } else {
                    doc.add(new Paragraph("Không gian: " + nvl(survey.getVenueType()) + " | Kích thước: " + nvl(survey.getDimensions()), bodyFont));
                    doc.add(new Paragraph("Nguồn điện: " + nvl(survey.getPowerSupply()) + " | Lối vận chuyển: " + nvl(survey.getAccessLogistics()), bodyFont));
                    doc.add(new Paragraph("Giờ lắp đặt: " + nvl(survey.getSetupTime()) + " | Giờ tháo dỡ: " + nvl(survey.getTeardownTime()), bodyFont));
                    if (survey.getTechnicalNotes() != null && !survey.getTechnicalNotes().isBlank()) {
                        doc.add(new Paragraph("Ghi chú kỹ thuật: " + survey.getTechnicalNotes(), bodyFont));
                    }
                }
            }

            Paragraph termsHeading = sectionTitle("IV. ĐIỀU KHOẢN CAM KẾT & KÝ QUỸ SÀN", sectionFont);
            termsHeading.setSpacingBefore(8f);
            doc.add(termsHeading);
            Paragraph terms = new Paragraph(nvl(contract.getTermsSummary()), bodyFont);
            terms.setSpacingAfter(12f);
            doc.add(terms);

            doc.add(sectionTitle("V. XÁC NHẬN KÝ KẾT ĐIỆN TỬ", sectionFont));
            PdfPTable sigTable = new PdfPTable(2);
            sigTable.setWidthPercentage(100);
            sigTable.setSpacingBefore(4f);
            sigTable.addCell(signatureCell("ĐẠI DIỆN BÊN A (NHÀ TỔ CHỨC)",
                    Boolean.TRUE.equals(contract.getOrganizerSigned()),
                    contract.getOrganizerSignedBy(),
                    contract.getOrganizerSignedAt(),
                    labelFont, bodyFont));
            sigTable.addCell(signatureCell("ĐẠI DIỆN BÊN B (ĐỐI TÁC DỊCH VỤ)",
                    Boolean.TRUE.equals(contract.getVendorSigned()),
                    contract.getVendorSignedBy(),
                    contract.getVendorSignedAt(),
                    labelFont, bodyFont));
            doc.add(sigTable);

            doc.close();
            return out.toByteArray();
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Không thể tạo file PDF hợp đồng", ex);
        }
    }

    private BookingContract buildDefaultContract(ServiceBooking booking) {
        long quoted = booking.getQuotedPrice() != null ? booking.getQuotedPrice() : 0L;
        long deposit = booking.getDepositAmount() != null ? booking.getDepositAmount() : 0L;
        long remainder = Math.max(0L, quoted - deposit);

        StringBuilder scopeBuilder = new StringBuilder();
        scopeBuilder.append("Gói dịch vụ: ").append(nvl(booking.getServiceName()))
                .append(" (Sự kiện: ").append(nvl(booking.getEventName())).append(")");

        ServicePackage pkg = booking.getServiceId() != null
                ? servicePackages.findById(booking.getServiceId()).orElse(null)
                : null;
        if (pkg != null) {
            if (pkg.getCapacity() != null && !pkg.getCapacity().isBlank()) {
                scopeBuilder.append("\nQuy mô phục vụ: ").append(pkg.getCapacity().trim());
            }
            if (pkg.getDescription() != null && !pkg.getDescription().isBlank()) {
                scopeBuilder.append("\nMô tả dịch vụ: ").append(pkg.getDescription().trim());
            }
            if (pkg.getIncludedItems() != null && !pkg.getIncludedItems().isEmpty()) {
                scopeBuilder.append("\nThiết bị & hạng mục bàn giao:");
                for (String item : pkg.getIncludedItems()) {
                    if (item != null && !item.isBlank()) {
                        scopeBuilder.append("\n  • ").append(item.trim());
                    }
                }
            }
        }
        if (booking.getNotes() != null && !booking.getNotes().isBlank()) {
            scopeBuilder.append("\nGhi chú bàn giao & yêu cầu bổ sung: ").append(booking.getNotes().trim());
        }
        String scope = scopeBuilder.toString();

        String terms = "1. Tiền cọc được giữ ký quỹ an toàn tại sàn Prestige Planner (Escrow) cho tới khi hoàn thành dịch vụ.\n"
                + "2. Bên B cam kết thực hiện đúng phạm vi công việc và thông số kỹ thuật đã xác nhận trong Phiếu khảo sát mặt bằng, không tự ý phát sinh chi phí nếu điều kiện mặt bằng đúng cam kết.\n"
                + "3. Sau khi Bên B hoàn tất bàn giao, Bên A kiểm tra và xác nhận nghiệm thu trên hệ thống để giải ngân phần còn lại.\n"
                + "4. Mọi tranh chấp (nếu có) được xử lý dựa trên hợp đồng điện tử, phiếu khảo sát và lịch sử trao đổi lưu trữ trên nền tảng.";

        return BookingContract.builder()
                .bookingId(booking.getId())
                .contractNumber("HD-" + booking.getId())
                .contractStatus(booking.getContractStatus() != null ? booking.getContractStatus() : "DRAFT")
                .scopeOfWork(scope)
                .termsSummary(terms)
                .quotedPrice(quoted)
                .depositAmount(deposit)
                .remainderAmount(remainder)
                .organizerSigned(false)
                .vendorSigned(false)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private ServiceBooking authorizedBooking(String bookingId, Jwt jwt) {
        ServiceBooking booking = bookings.findById(bookingId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn dịch vụ"));
        String role = jwt.getClaimAsString("role");
        String userId = jwt.getClaimAsString("userId");
        boolean allowed = "ADMIN".equals(role) || "ROLE_ADMIN".equals(role)
                || ("ORGANIZER".equals(role) && userId != null && userId.equals(booking.getOrganizerId()))
                || ("VENDOR".equals(role) && userId != null && userId.equals(booking.getVendorId()));
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền truy cập đơn dịch vụ này");
        }
        return booking;
    }

    private void requireRole(Jwt jwt, String expectedRole, String expectedUserId, String message) {
        String role = jwt.getClaimAsString("role");
        String userId = jwt.getClaimAsString("userId");
        if (!expectedRole.equals(role) || userId == null || !Objects.equals(userId, expectedUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, message);
        }
    }

    private String computeContractHash(BookingContract c) {
        try {
            String raw = String.join("|",
                    nvl(c.getContractNumber()),
                    nvl(c.getBookingId()),
                    String.valueOf(c.getQuotedPrice()),
                    String.valueOf(c.getDepositAmount()),
                    nvl(c.getScopeOfWork()),
                    String.valueOf(c.getOrganizerSignedAt()),
                    String.valueOf(c.getVendorSignedAt()));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            return null;
        }
    }

    private BaseFont loadFont(String classpathLocation, String fallback) {
        try (InputStream is = new ClassPathResource(classpathLocation).getInputStream()) {
            byte[] bytes = is.readAllBytes();
            return BaseFont.createFont(classpathLocation, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, bytes, null);
        } catch (Exception ex) {
            try {
                return BaseFont.createFont(fallback, BaseFont.CP1252, BaseFont.NOT_EMBEDDED);
            } catch (Exception ignored) {
                throw new IllegalStateException("Cannot initialize PDF font", ignored);
            }
        }
    }

    private Paragraph sectionTitle(String title, Font font) {
        Paragraph p = new Paragraph(title, font);
        p.setSpacingAfter(4f);
        return p;
    }

    private PdfPCell infoCell(String title, String content, Font titleFont, Font bodyFont) {
        PdfPCell cell = new PdfPCell();
        cell.setPadding(8f);
        cell.setBorderColor(new Color(226, 232, 240));
        cell.addElement(new Paragraph(title, titleFont));
        cell.addElement(new Paragraph(content, bodyFont));
        return cell;
    }

    private PdfPCell signatureCell(String title, boolean signed, String signer, Instant at, Font titleFont, Font bodyFont) {
        PdfPCell cell = new PdfPCell();
        cell.setPadding(10f);
        cell.setBorderColor(new Color(226, 232, 240));
        cell.addElement(new Paragraph(title, titleFont));
        if (signed) {
            cell.addElement(new Paragraph("Đã ký xác nhận: " + nvl(signer), bodyFont));
            cell.addElement(new Paragraph("Thời gian: " + (at != null ? VN_TIME_FMT.format(at) : "--"), bodyFont));
        } else {
            cell.addElement(new Paragraph("Chưa ký xác nhận", bodyFont));
        }
        return cell;
    }

    private String contractStatusLabel(String status) {
        if ("SIGNED".equals(status)) return "Đã ký đủ 2 bên";
        if ("PARTIALLY_SIGNED".equals(status)) return "Chờ bên còn lại ký";
        return "Bản nháp";
    }

    private String formatVnd(Long amount) {
        long val = amount != null ? amount : 0L;
        return NumberFormat.getInstance(new Locale("vi", "VN")).format(val) + " đ";
    }

    private String text(Object val) {
        if (val == null) return null;
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private String nvl(String s) {
        return s != null && !s.isBlank() ? s : "--";
    }
}
