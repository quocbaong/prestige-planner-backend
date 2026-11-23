package com.prestigeplanner.marketplace.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Entity @Table(name="marketplace_settings") @Getter @Setter @NoArgsConstructor
public class MarketplaceSetting {
    @Id @Column(name="setting_key") private String key;
    @Column(name="setting_value") private String value;
    @Column(name="updated_at") private Instant updatedAt;
    @Column(name="updated_by") private String updatedBy;
}
