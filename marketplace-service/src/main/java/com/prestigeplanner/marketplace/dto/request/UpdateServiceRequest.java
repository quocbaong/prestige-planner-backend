package com.prestigeplanner.marketplace.dto.request;

import lombok.*;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateServiceRequest {

    private String name;
    private String categoryId;
    private String categoryName;
    private Long price;
    private String priceUnit;
    private Integer depositRate;
    private String leadTime;
    private String capacity;
    private String description;
    private String imageUrl;
    private List<String> includedItems;
    private String cancellationPolicy;
    private String status;
}
