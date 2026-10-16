package com.prestigeplanner.marketplace.config;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final ServicePackageRepository serviceRepository;
    private final ServiceBookingRepository bookingRepository;

    @Override
    public void run(String... args) {
        if (serviceRepository.count() == 0) {
            log.info("Seeding initial service packages into marketplace database...");

            ServicePackage s1 = ServicePackage.builder()
                    .id("SRV-001")
                    .name("Gói âm thanh biểu diễn sân khấu ngoài trời (Quy mô 500 khách)")
                    .categoryId("sound_light")
                    .categoryName("Âm thanh & Ánh sáng")
                    .vendorId("VND-001")
                    .vendorName("SoundMaster Pro Vietnam")
                    .vendorPhone("0912 345 678")
                    .vendorEmail("booking@soundmaster.vn")
                    .vendorAvatar("https://images.unsplash.com/photo-1534528741775-53994a69daeb?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.9)
                    .vendorVerified(true)
                    .price(18500000L)
                    .priceUnit("gói / buổi")
                    .depositRate(30)
                    .status("ACTIVE")
                    .leadTime("3 giờ trước sự kiện")
                    .capacity("300 - 600 khách")
                    .rating(4.9)
                    .reviewCount(42)
                    .bookingsCount(78)
                    .revenue("144.3M")
                    .imageUrl("https://images.unsplash.com/photo-1470225620780-dba8ba36b745?auto=format&fit=crop&w=800&q=80")
                    .description("Hệ thống âm thanh Line Array RCF chuyên nghiệp chuẩn quốc tế, phù hợp cho lễ hội âm nhạc, gala dinner, hội nghị doanh nghiệp ngoài trời.")
                    .includedItems(List.of(
                            "04 Thùng Line Array RCF Active HDL-20A",
                            "02 Subwoofer kép 18-inch công suất lớn",
                            "04 Loa Monitor kiểm âm sân khấu",
                            "Bàn Mixer Digital Behringer X32 kèm iPad điều khiển",
                            "04 Micro không dây Shure ULX-D chuyên dụng vocal",
                            "02 Kỹ thuật viên Sound Engineer phụ trách âm thanh trực tiếp"
                    ))
                    .cancellationPolicy("Hoàn 100% cọc trước 7 ngày, hoàn 50% trước 3 ngày, không hoàn cọc trong vòng 48h trước sự kiện.")
                    .adminNote("Hồ sơ kỹ thuật đầy đủ, thiết bị đạt tiêu chuẩn âm thanh sân khấu ngoài trời.")
                    .createdAt(LocalDateTime.now().minusDays(30))
                    .approvedAt(LocalDateTime.now().minusDays(29))
                    .build();

            ServicePackage s2 = ServicePackage.builder()
                    .id("SRV-002")
                    .name("Gói trang trí Backdrop & Không gian Check-in Floral Luxury")
                    .categoryId("stage_decor")
                    .categoryName("Sân khấu & Trang trí")
                    .vendorId("VND-002")
                    .vendorName("ArtDeco Event Design")
                    .vendorPhone("0938 112 233")
                    .vendorEmail("hello@artdecoevent.vn")
                    .vendorAvatar("https://images.unsplash.com/photo-1507003211169-0a1dd7228f2d?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(5.0)
                    .vendorVerified(true)
                    .price(24000000L)
                    .priceUnit("gói trọn gói")
                    .depositRate(40)
                    .status("ACTIVE")
                    .leadTime("5 giờ trước sự kiện")
                    .capacity("Không giới hạn")
                    .rating(5.0)
                    .reviewCount(36)
                    .bookingsCount(52)
                    .revenue("124.8M")
                    .imageUrl("https://images.unsplash.com/photo-1519741497674-611481863552?auto=format&fit=crop&w=800&q=80")
                    .description("Thiết kế không gian đón khách và chụp ảnh lưu niệm phong cách hiện đại kết hợp hoa tươi 100%, bảng chữ mica đèn LED neon theo nhận diện thương hiệu.")
                    .includedItems(List.of(
                            "Backdrop kích thước 4m x 2.8m kết cấu khung ván định hình cao cấp",
                            "Cụm hoa tươi nghệ thuật phối tone màu thương hiệu",
                            "Logo nổi mica gương phát sáng LED viền Neon flex",
                            "04 Đèn Spotlight chiếu sáng chụp ảnh chuyên nghiệp",
                            "Thảm trải sàn đón khách màu đỏ/xanh/ghi cao cấp 10m",
                            "Đội ngũ thi công và bàn giao trước giờ đón khách 1 giờ"
                    ))
                    .cancellationPolicy("Hoàn cọc 70% trước 10 ngày do hoa tươi đã đặt trước tại vườn.")
                    .adminNote("Thiết kế đẹp mắt, cam kết đúng chất liệu hoa tươi nhập khẩu.")
                    .createdAt(LocalDateTime.now().minusDays(25))
                    .approvedAt(LocalDateTime.now().minusDays(24))
                    .build();

            ServicePackage s3 = ServicePackage.builder()
                    .id("SRV-003")
                    .name("MC Song ngữ Anh - Việt sự kiện Hội nghị Doanh nghiệp & Gala")
                    .categoryId("mc_host")
                    .categoryName("MC & Hoạt náo")
                    .vendorId("VND-003")
                    .vendorName("Minh Hoàng (Host & Moderator)")
                    .vendorPhone("0909 888 777")
                    .vendorEmail("minhhoang.mc@gmail.com")
                    .vendorAvatar("https://images.unsplash.com/photo-1500648767791-00dcc994a43e?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.8)
                    .vendorVerified(true)
                    .price(8500000L)
                    .priceUnit("buổi (4 giờ)")
                    .depositRate(50)
                    .status("ACTIVE")
                    .leadTime("1 giờ trước sự kiện")
                    .capacity("100 - 1.000 khách")
                    .rating(4.8)
                    .reviewCount(29)
                    .bookingsCount(64)
                    .revenue("54.4M")
                    .imageUrl("https://images.unsplash.com/photo-1516450360452-9312f5e86fc7?auto=format&fit=crop&w=800&q=80")
                    .description("MC dẫn dắt chuẩn phong thái truyền hình, khả năng ứng biến linh hoạt, phát âm tiếng Anh chuẩn bản xứ, kinh nghiệm trên 6 năm dẫn dắt hội nghị cấp cao.")
                    .includedItems(List.of(
                            "Họp duyệt kịch bản (Run-through) trực tiếp với BTC trước 1 ngày",
                            "Trang phục Vest / Áo dài truyền thống trang trọng theo yêu cầu",
                            "Điều phối minigame / lễ vinh danh / quay số trúng thưởng",
                            "Hỗ trợ phiên dịch ngắn các câu hỏi thảo luận tọa đàm (Q&A)"
                    ))
                    .cancellationPolicy("Đổi lịch miễn phí trước 5 ngày, hoàn cọc 80% nếu báo trước 7 ngày.")
                    .adminNote("MC có hồ sơ chứng chỉ IELTS 8.0 và profile dẫn dắt truyền hình uy tín.")
                    .createdAt(LocalDateTime.now().minusDays(20))
                    .approvedAt(LocalDateTime.now().minusDays(19))
                    .build();

            ServicePackage s4 = ServicePackage.builder()
                    .id("SRV-004")
                    .name("Gói chụp ảnh sự kiện phóng sự & Quay Highlight 4K Flycam")
                    .categoryId("media_photo")
                    .categoryName("Quay phim & Chụp ảnh")
                    .vendorId("VND-004")
                    .vendorName("Lumina Media Studio")
                    .vendorPhone("0977 654 321")
                    .vendorEmail("lumina.media@gmail.com")
                    .vendorAvatar("https://images.unsplash.com/photo-1494790108377-be9c29b29330?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.9)
                    .vendorVerified(true)
                    .price(12000000L)
                    .priceUnit("gói 1 ngày")
                    .depositRate(30)
                    .status("PENDING") // Chờ admin duyệt
                    .leadTime("1 giờ trước sự kiện")
                    .capacity("Toàn bộ sự kiện")
                    .rating(4.9)
                    .reviewCount(18)
                    .bookingsCount(22)
                    .revenue("26.4M")
                    .imageUrl("https://images.unsplash.com/photo-1516035069371-29a1b244cc32?auto=format&fit=crop&w=800&q=80")
                    .description("Đội ngũ 2 thợ ảnh Sony Alpha A7IV + 1 thợ quay video 4K kèm Flycam DJI Mavic 3 Pro, ghi trọn từng khoảnh khắc cảm xúc và khoảnh khắc quan trọng.")
                    .includedItems(List.of(
                            "02 Nhiếp ảnh gia chụp không giới hạn số lượng ảnh",
                            "01 Quay phim chính ghi hình toàn bộ nghi thức & hội nghị",
                            "Flycam trên cao ghi cảnh toàn thể khuôn viên sự kiện",
                            "Trả toàn bộ ảnh gốc ngay sau khi kết thúc sự kiện",
                            "Hậu kỳ 80-120 ảnh xuất sắc nhất trong vòng 24 giờ",
                            "01 Video Clip Highlight thời lượng 3-5 phút Full HD/4K lồng nhạc"
                    ))
                    .cancellationPolicy("Hoàn 100% nếu sự kiện bị hoãn do thời tiết bất khả kháng hoặc báo trước 7 ngày.")
                    .adminNote("Chờ duyệt giấy phép bay Flycam tại khu vực trung tâm.")
                    .createdAt(LocalDateTime.now().minusDays(2))
                    .build();

            ServicePackage s5 = ServicePackage.builder()
                    .id("SRV-005")
                    .name("Tiệc Teabreak bánh ngọt cao cấp & Trà thảo mộc tự nhiên")
                    .categoryId("catering")
                    .categoryName("Tiệc & Ẩm thực")
                    .vendorId("VND-005")
                    .vendorName("Delight Catering & Bakery")
                    .vendorPhone("0903 445 566")
                    .vendorEmail("contact@delightcatering.vn")
                    .vendorAvatar("https://images.unsplash.com/photo-1522075469751-3a6694fb2f61?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.7)
                    .vendorVerified(true)
                    .price(85000L)
                    .priceUnit("người (tối thiểu 50 suất)")
                    .depositRate(50)
                    .status("ACTIVE")
                    .leadTime("2 giờ trước giờ nghỉ")
                    .capacity("50 - 500 khách")
                    .rating(4.7)
                    .reviewCount(24)
                    .bookingsCount(45)
                    .revenue("38.2M")
                    .imageUrl("https://images.unsplash.com/photo-1555244162-803834f70033?auto=format&fit=crop&w=800&q=80")
                    .description("Bàn tiệc trà bánh phong cách Âu thanh lịch, 8 món bánh mặn ngọt tươi trong ngày cùng hoa quả tươi theo mùa và trà Earl Grey/nước ép nguyên chất.")
                    .includedItems(List.of(
                            "04 Loại bánh mặn (Croissant trứng muối, mini burger, pate chaud...)",
                            "04 Loại bánh ngọt (Tiramisu mini, mousse dâu tây, su kem, tart trái cây)",
                            "03 Loại trái cây tươi gọt sẵn chuẩn bị lạnh",
                            "Trà thảo mộc mật ong, cafe pha máy, nước cam ép tươi",
                            "Dụng cụ tiệc đĩa sứ, nĩa bạc, ly thủy tinh và khăn trải bàn cao cấp",
                            "Nhân viên phục vụ chỉnh trang bàn tiệc xuyên suốt giờ nghỉ"
                    ))
                    .cancellationPolicy("Chốt số lượng suất ăn trước 48 giờ. Hủy trước 3 ngày hoàn 50% cọc.")
                    .adminNote("Đã xuất trình Giấy chứng nhận cơ sở đủ điều kiện An toàn vệ sinh thực phẩm.")
                    .createdAt(LocalDateTime.now().minusDays(15))
                    .approvedAt(LocalDateTime.now().minusDays(14))
                    .build();

            ServicePackage s6 = ServicePackage.builder()
                    .id("SRV-006")
                    .name("Hệ thống ánh sáng Moving Head Beam & Par LED sân khấu")
                    .categoryId("sound_light")
                    .categoryName("Âm thanh & Ánh sáng")
                    .vendorId("VND-001")
                    .vendorName("SoundMaster Pro Vietnam")
                    .vendorPhone("0912 345 678")
                    .vendorEmail("booking@soundmaster.vn")
                    .vendorAvatar("https://images.unsplash.com/photo-1534528741775-53994a69daeb?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.8)
                    .vendorVerified(true)
                    .price(14500000L)
                    .priceUnit("gói / buổi")
                    .depositRate(30)
                    .status("PAUSED")
                    .leadTime("3 giờ trước sự kiện")
                    .capacity("Sân khấu 60m²")
                    .rating(4.8)
                    .reviewCount(15)
                    .bookingsCount(30)
                    .revenue("43.5M")
                    .imageUrl("https://images.unsplash.com/photo-1508700115892-45ecd05ae2ad?auto=format&fit=crop&w=800&q=80")
                    .description("Gói hiệu ứng ánh sáng chuyên nghiệp điều khiển qua bàn DMX GrandMA, tạo không khí bùng nổ cho tiết mục nghệ thuật hoặc trang trọng cho lễ trao giải.")
                    .includedItems(List.of(
                            "08 Đèn Moving Head Beam 380W cực nét",
                            "16 Đèn Par LED 54 bóng 3W nhuộm màu sân khấu",
                            "04 Đèn Par COB 200W vàng nắng rọi mặt nhân vật",
                            "02 Máy tạo khói Haze 3000W tạo luồng ánh sáng",
                            "Bàn điều khiển DMX chuyên nghiệp lập trình theo nhạc"
                    ))
                    .cancellationPolicy("Hoàn 100% trước 5 ngày.")
                    .adminNote("Đã duyệt đạt chuẩn an toàn phòng cháy chữa cháy đối với đèn công suất cao.")
                    .createdAt(LocalDateTime.now().minusDays(18))
                    .approvedAt(LocalDateTime.now().minusDays(17))
                    .build();

            ServicePackage s7 = ServicePackage.builder()
                    .id("SRV-007")
                    .name("Màn hình LED P3 Indoor Cabinet nhôm đúc (24m²) kèm Bộ xử lý 4K")
                    .categoryId("equipment")
                    .categoryName("Màn hình LED & Thiết bị")
                    .vendorId("VND-006")
                    .vendorName("VisionTech LED Solutions")
                    .vendorPhone("0988 223 344")
                    .vendorEmail("info@visiontechled.vn")
                    .vendorAvatar("https://images.unsplash.com/photo-1535713875002-d1d0cf377fde?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(5.0)
                    .vendorVerified(true)
                    .price(16800000L)
                    .priceUnit("ngày (6m x 4m)")
                    .depositRate(35)
                    .status("PENDING") // Chờ admin duyệt
                    .leadTime("4 giờ trước sự kiện")
                    .capacity("Khán phòng 200 - 800 người")
                    .rating(5.0)
                    .reviewCount(9)
                    .bookingsCount(14)
                    .revenue("18.2M")
                    .imageUrl("https://images.unsplash.com/photo-1517457373958-b7bdd4587205?auto=format&fit=crop&w=800&q=80")
                    .description("Màn hình LED P3 độ phân giải cao, tần số quét 3840Hz chống sọc khi ghi hình, màu sắc sống động sắc nét cho trình chiếu slide và video doanh nghiệp.")
                    .includedItems(List.of(
                            "24m² Cabinet nhôm đúc P3 siêu phẳng",
                            "Khung giàn truss chịu lực định vị an toàn",
                            "Bộ xử lý hình ảnh Video Processor 4K Novastar",
                            "01 Kỹ thuật viên vận hành hình ảnh trực tiếp suốt chương trình",
                            "Dây tín hiệu quang học chống nhiễu chuyên dụng"
                    ))
                    .cancellationPolicy("Hoàn 100% trước 7 ngày, hoàn 50% trước 3 ngày.")
                    .adminNote("Mới gửi đăng ký, cần kiểm tra kích thước lắp đặt thực tế.")
                    .createdAt(LocalDateTime.now().minusDays(1))
                    .build();

            ServicePackage s8 = ServicePackage.builder()
                    .id("SRV-008")
                    .name("Ban nhạc Acoustic & Ca sĩ biểu diễn tiệc Gala mở màn")
                    .categoryId("sound_light")
                    .categoryName("Âm thanh & Ánh sáng")
                    .vendorId("VND-007")
                    .vendorName("Harmonia Live Band")
                    .vendorPhone("0945 778 899")
                    .vendorEmail("harmoniaband@gmail.com")
                    .vendorAvatar("https://images.unsplash.com/photo-1570295999919-56ceb5ecca61?auto=format&fit=crop&w=200&q=80")
                    .vendorRating(4.6)
                    .vendorVerified(false)
                    .price(9000000L)
                    .priceUnit("set 90 phút (4 thành viên)")
                    .depositRate(40)
                    .status("REVISION")
                    .leadTime("1 giờ trước giờ diễn")
                    .capacity("Tiệc 50 - 300 khách")
                    .rating(4.6)
                    .reviewCount(12)
                    .bookingsCount(20)
                    .revenue("18.0M")
                    .imageUrl("https://images.unsplash.com/photo-1465847899084-d164df4dedc6?auto=format&fit=crop&w=800&q=80")
                    .description("Band gồm 1 Ca sĩ chính, 1 Guitarist, 1 Cajon/Drums và 1 Keyboardist trình diễn các bài hát Pop Ballad, Jazz nhẹ nhàng và nhạc trẻ sôi động.")
                    .includedItems(List.of(
                            "Biểu diễn liên tục 90 phút (2 set x 45 phút)",
                            "Hát theo danh sách yêu cầu của BTC (đăng ký trước 3 ngày)",
                            "Giao lưu đệm đàn cho khách tham gia hát góp vui",
                            "Tự túc nhạc cụ cá nhân cao cấp"
                    ))
                    .cancellationPolicy("Báo hoãn trước 5 ngày được dời lịch 1 lần miễn phí.")
                    .revisionReason("Vui lòng bổ sung hồ sơ nghệ sĩ và link video sample trình diễn thực tế trên sân khấu để Ban Quản Trị thẩm định chất lượng nghệ thuật.")
                    .createdAt(LocalDateTime.now().minusDays(4))
                    .build();

            serviceRepository.saveAll(List.of(s1, s2, s3, s4, s5, s6, s7, s8));
            log.info("Successfully seeded 8 service packages.");
        }

        if (bookingRepository.count() == 0) {
            log.info("Seeding initial service bookings...");

            ServiceBooking b1 = ServiceBooking.builder()
                    .id("BKG-2026-001")
                    .serviceId("SRV-001")
                    .serviceName("Gói âm thanh biểu diễn sân khấu ngoài trời (Quy mô 500 khách)")
                    .vendorId("VND-001")
                    .vendorName("SoundMaster Pro Vietnam")
                    .vendorPhone("0912 345 678")
                    .vendorEmail("booking@soundmaster.vn")
                    .organizerId("ORG-001")
                    .organizerName("Công ty Sự kiện Sài Gòn (Saigon Events)")
                    .organizerPhone("0901 234 567")
                    .organizerEmail("organizer@prestigeplanner.com")
                    .eventId("EVT-001")
                    .eventName("Tech Vision Summit 2026")
                    .eventDate("28/11/2026")
                    .eventLocation("Trung tâm Hội chợ và Triển lãm Sài Gòn (SECC), Q.7")
                    .quotedPrice(18500000L)
                    .depositAmount(5550000L)
                    .status("ACCEPTED")
                    .notes("Cần setup sớm trước 13h00 để tổng duyệt tiết mục văn nghệ mở màn cùng ban nhạc.")
                    .createdAt(LocalDateTime.now().minusDays(2))
                    .build();

            ServiceBooking b2 = ServiceBooking.builder()
                    .id("BKG-2026-002")
                    .serviceId("SRV-003")
                    .serviceName("MC Song ngữ Anh - Việt sự kiện Hội nghị Doanh nghiệp & Gala")
                    .vendorId("VND-003")
                    .vendorName("Minh Hoàng (Host & Moderator)")
                    .vendorPhone("0909 888 777")
                    .vendorEmail("minhhoang.mc@gmail.com")
                    .organizerId("ORG-001")
                    .organizerName("Công ty Sự kiện Sài Gòn (Saigon Events)")
                    .organizerPhone("0901 234 567")
                    .organizerEmail("organizer@prestigeplanner.com")
                    .eventId("EVT-001")
                    .eventName("Tech Vision Summit 2026")
                    .eventDate("28/11/2026")
                    .eventLocation("Trung tâm Hội nghị White Palace Hoàng Văn Thụ")
                    .quotedPrice(8500000L)
                    .depositAmount(4250000L)
                    .status("REQUESTED")
                    .notes("Dẫn dắt phiên tọa đàm bàn tròn (Panel discussion) có 3 diễn giả quốc tế người Singapore và Mỹ.")
                    .createdAt(LocalDateTime.now().minusDays(1))
                    .build();

            bookingRepository.saveAll(List.of(b1, b2));
            log.info("Successfully seeded 2 service bookings.");
        }
    }
}
