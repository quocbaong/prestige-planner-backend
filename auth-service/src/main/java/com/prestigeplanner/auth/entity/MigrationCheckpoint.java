package com.prestigeplanner.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "migration_checkpoint")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MigrationCheckpoint {
    @Id
    @Column(name = "migration_id")
    private String checkpointKey;

    @Column(name = "source_count")
    private long sourceCount;

    @Column(name = "destination_count")
    private long destinationCount;

    @Column(name = "source_checksum")
    private String sourceChecksum;

    @Column(name = "destination_checksum")
    private String destinationChecksum;

    @Column(name = "status")
    private String status;

    @Column(name = "completed_at")
    private Instant capturedAt;
}
