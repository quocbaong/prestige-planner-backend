package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "vendor_chat_metrics")
@Getter
@NoArgsConstructor
public class VendorChatMetrics {
    @Id
    @Column(name = "vendor_id", length = 64)
    private String vendorId;
    @Column(nullable = false)
    private long version;
    @Column(name = "response_rate", nullable = false)
    private double responseRate;
    @Column(name = "avg_response_minutes")
    private Integer avgResponseMinutes;
}
