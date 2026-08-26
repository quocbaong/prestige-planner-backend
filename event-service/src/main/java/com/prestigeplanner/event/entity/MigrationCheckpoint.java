package com.prestigeplanner.event.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.hibernate.annotations.JdbcTypeCode;

import java.sql.Types;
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
    @Column(name = "checkpoint_key", length = 200, nullable = false)
    private String checkpointKey;

    @Column(name = "source_count", nullable = false)
    private long sourceCount;

    @Column(name = "destination_count", nullable = false)
    private long destinationCount;

    @Column(name = "source_checksum", columnDefinition = "char(64)", nullable = false)
    @JdbcTypeCode(Types.CHAR)
    private String sourceChecksum;

    @Column(name = "destination_checksum", columnDefinition = "char(64)", nullable = false)
    @JdbcTypeCode(Types.CHAR)
    private String destinationChecksum;

    @Column(name = "status", length = 20, nullable = false)
    private String status;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;
}
