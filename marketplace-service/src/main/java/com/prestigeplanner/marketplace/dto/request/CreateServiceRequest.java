package com.prestigeplanner.marketplace.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.*;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateServiceRequest {

    @NotBlank(message = "Tên dịch vụ không được để trống")
    private String name;

    @NotBlank(message = "Danh mục không được để trống")
    private String categoryId;

    private String categoryName;

    @NotNull(message = "Giá không được để trống")
    @Positive(message = "Giá phải lớn hơn 0")
    private Long price;

    private String priceUnit;

    private Integer depositRate;

    private String leadTime;

    private String capacity;

    private String description;

    private String imageUrl;

    private List<String> includedItems;

    private String cancellationPolicy;

    private String vendorId;

    private String vendorName;

    private String vendorPhone;

    private String vendorEmail;

    private String vendorAvatar;

    private String status;
}
