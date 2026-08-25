package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.MigrationCheckpoint;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MigrationCheckpointRepository extends JpaRepository<MigrationCheckpoint, String> {}
