package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "payment_settings")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentSetting {
    @Id
    @Column(name = "setting_key")
    private String settingKey;
    @Column(name = "setting_value") private String settingValue;
    private String owner;
    @Column(name = "source_namespace") private String sourceNamespace;
    @Column(name = "updated_at") private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void onWrite() {
        if (owner == null) owner = "Payment";
        updatedAt = Instant.now();
    }
}
