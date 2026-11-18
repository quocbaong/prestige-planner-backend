package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateServicePostRequest {

    @NotBlank(message = "Tiêu đề bài đăng không được để trống")
    private String title;

    @NotBlank(message = "Danh mục không được để trống")
    private String categoryId;

    private String categoryName;

    private String eventId;

    @NotBlank(message = "Tên sự kiện không được để trống")
    private String eventName;

    private String eventDate;

    private String eventLocation;

    @NotNull(message = "Ngân sách dự kiến không được để trống")
    private Long budget;

    private Integer expectedAttendees;

    @NotBlank(message = "Mô tả chi tiết không được để trống")
    private String description;

    private List<String> requiredItems;

    private String deadline;

    private String organizerPhone;

    private String organizerEmail;

    private String organizerAvatar;
}

