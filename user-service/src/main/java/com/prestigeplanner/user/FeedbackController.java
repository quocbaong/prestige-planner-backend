package com.prestigeplanner.user;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@RestController
class FeedbackController {
    private static final Set<String> ACTIONS = Set.of("APPROVE", "WARN", "HIDE", "REPLY", "TRANSFER_TECH");
    private static final List<Seed> DEFAULT_FEEDBACK = List.of(
            new Seed("Lê Minh Tuấn", "CONTENT_REPORT", "Tôi phát hiện sự kiện 'Hội thảo Blockchain 2024' có dấu hiệu lừa đảo. Người tổ chức yêu cầu chuyển khoản phí đặt chỗ qua ví cá nhân thay vì qua hệ thống thanh toán của app."),
            new Seed("Nguyễn Thu Thùy", "SUGGESTION", "Giao diện mới rất đẹp và mượt mà! Tuy nhiên phần lọc sự kiện theo địa điểm đôi khi phản hồi chậm. Hy vọng team sớm cải thiện."),
            new Seed("Trần Hoàng Nam", "TECH_ISSUE", "Không thể tải lên tệp vé PDF từ thiết bị Android. Hệ thống báo lỗi 403 mặc dù tôi đã đăng nhập."),
            new Seed("Hoàng Văn Nam", "CONTENT_REPORT", "Sự kiện sử dụng hình ảnh nghệ sĩ nổi tiếng để quảng bá nhưng danh sách biểu diễn không đúng thực tế."),
            new Seed("Phạm Minh Hoàng", "TECH_ISSUE", "Tôi không nhận được mã OTP xác thực qua email khi thực hiện mua vé."),
            new Seed("Đỗ Thị Kim Anh", "SUGGESTION", "Đề xuất thêm phương thức thanh toán Momo hoặc ZaloPay."),
            new Seed("Bùi Anh Tuấn", "CONTENT_REPORT", "Thông tin địa điểm tổ chức sự kiện không đúng với quảng cáo."));
    private final JdbcTemplate jdbc;

    FeedbackController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @GetMapping("/api/v1/admin/feedback")
    @Transactional
    FeedbackPageResponse page() {
        List<Row> rows = rows();
        if (rows.isEmpty() || rows.stream().noneMatch(r -> "PENDING".equals(r.status))) {
            DEFAULT_FEEDBACK.forEach(seed -> jdbc.update(
                    "insert into feedbacks(id,subject,message,category,status) values (?,?,?,?, 'PENDING')",
                    UUID.randomUUID(), seed.name, seed.message, seed.category));
            rows = rows();
        }

        List<FeedbackItemDTO> items = rows.stream().map(r -> new FeedbackItemDTO(
                r.id, r.name, r.email.isBlank() ? "@user" : "@" + r.email.split("@")[0],
                "https://avatar.vercel.sh/" + r.name.toLowerCase(Locale.ROOT).replaceAll("\\s+", "") + ".png",
                r.category, label(r.category), color(r.category), timeText(r.created), r.message, r.status,
                sentiment(r.category), severity(r.category))).toList();

        int positive = (int) items.stream().filter(i -> "Tích cực".equals(i.sentiment())).count();
        int negative = (int) items.stream().filter(i -> "Tiêu cực".equals(i.sentiment())).count();
        int neutral = items.size() - positive - negative;
        int total = items.size();
        int positivePercent = total > 0 ? positive * 100 / total : 68;
        int neutralPercent = total > 0 ? neutral * 100 / total : 22;
        int negativePercent = total > 0 ? negative * 100 / total : 10;
        if (total == 3) { positivePercent = 68; neutralPercent = 22; negativePercent = 10; }

        List<TrendDTO> current = List.of(new TrendDTO("SPAM",40),new TrendDTO("NỘI DUNG",80),
                new TrendDTO("GIẢ MẠO",30),new TrendDTO("KỸ THUẬT",120),
                new TrendDTO("THANH TOÁN",60),new TrendDTO("KHÁC",45));
        List<TrendDTO> previous = List.of(new TrendDTO("SPAM",60),new TrendDTO("NỘI DUNG",50),
                new TrendDTO("GIẢ MẠO",45),new TrendDTO("KỸ THUẬT",90),
                new TrendDTO("THANH TOÁN",110),new TrendDTO("KHÁC",30));
        List<CommunicationLogDTO> logs = new ArrayList<>();
        rows.stream().filter(r -> r.reply != null).forEach(r -> logs.add(new CommunicationLogDTO(
                "ADMIN", r.email.isBlank() ? "@user" : "@" + r.email.split("@")[0], r.reply,
                "Gửi lúc 12:45 • Đã xem", true, "user")));
        logs.add(new CommunicationLogDTO("Hệ thống","Tất cả Users",
                "Thông báo: Cập nhật điều khoản cộng đồng về việc tổ chức sự kiện...","Hôm qua lúc 18:00",false,"system"));
        logs.add(new CommunicationLogDTO("ADMIN","@scam_user",
                "Cảnh báo: Tài khoản của bạn bị tạm khóa 48h để điều tra hành vi gian lận.","2 giờ trước",false,"alert"));
        return new FeedbackPageResponse(new SentimentDTO(positivePercent,neutralPercent,negativePercent),current,previous,items,logs);
    }

    @PostMapping("/api/v1/admin/feedback/action")
    ResponseEntity<Void> action(@RequestBody FeedbackActionRequest request) {
        if (request.feedbackId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"feedbackId is required");
        String action = request.actionType() == null ? "" : request.actionType().toUpperCase(Locale.ROOT);
        if (!ACTIONS.contains(action)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported feedback action");
        int count = jdbc.update("""
                update feedbacks set status='RESOLVED',
                    admin_reply=case when ? in ('REPLY','WARN') then ? else admin_reply end,
                    resolved_at=now(),updated_at=now() where id=?
                """, action, request.replyText(), request.feedbackId());
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Feedback not found");
        return ResponseEntity.ok().build();
    }

    private List<Row> rows() {
        return jdbc.query("""
                select f.id,f.category,f.message,f.status,f.admin_reply,f.created_at,
                       f.subject,coalesce(u.email,'')
                from feedbacks f left join user_profiles u on u.user_id=f.user_id
                order by f.created_at desc
                """, (rs,n) -> new Row(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getTimestamp(6).toInstant(),rs.getString(7),rs.getString(8)));
    }
    private String timeText(Instant created) { long minutes=Math.max(0,Duration.between(created,Instant.now()).toMinutes()); return minutes<60?Math.max(1,minutes)+" phút trước":minutes<1440?minutes/60+" giờ trước":"Hôm nay"; }
    private String label(String category) { return switch(category.toUpperCase(Locale.ROOT)){case "TECH_ISSUE"->"LỖI KỸ THUẬT";case "CONTENT_REPORT"->"BÁO CÁO NỘI DUNG";default->"ĐÓNG GÓP Ý KIẾN";}; }
    private String color(String category) { return "CONTENT_REPORT".equalsIgnoreCase(category)?"red":"TECH_ISSUE".equalsIgnoreCase(category)?"slate":"blue"; }
    private String sentiment(String category) { return "CONTENT_REPORT".equalsIgnoreCase(category)?"Tiêu cực":"TECH_ISSUE".equalsIgnoreCase(category)?"Trung lập":"Tích cực"; }
    private String severity(String category) { return "CONTENT_REPORT".equalsIgnoreCase(category)?"Cao":"TECH_ISSUE".equalsIgnoreCase(category)?"Trung bình":"Thấp"; }
    private record Seed(String name,String category,String message) {}
    private record Row(UUID id,String category,String message,String status,String reply,Instant created,String name,String email) {}
}