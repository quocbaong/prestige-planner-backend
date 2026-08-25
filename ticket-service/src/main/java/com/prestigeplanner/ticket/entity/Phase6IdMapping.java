package com.prestigeplanner.ticket.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "phase6_id_mapping")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Phase6IdMapping {
    @Column(name = "source_table")
    private String sourceTable;

    @Id
    @Column(name = "source_id")
    private UUID sourceId;

    @Column(name = "destination_table")
    private String destinationTable;

    @Column(name = "destination_id")
    private UUID destinationId;

    @Column(name = "checkpoint_key")
    private String checkpointKey;
}
