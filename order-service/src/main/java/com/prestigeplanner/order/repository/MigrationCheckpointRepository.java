package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.MigrationCheckpoint;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface MigrationCheckpointRepository extends JpaRepository<MigrationCheckpoint, String> {
    @Modifying
    @Transactional
    @Query(value = """
            insert into migration_checkpoint(checkpoint_key, source_count, destination_count, status)
            values (:key, :sourceCount, :destinationCount, :status)
            on conflict (checkpoint_key) do update set
                source_count = excluded.source_count,
                destination_count = excluded.destination_count,
                status = excluded.status,
                captured_at = now()
            """, nativeQuery = true)
    int upsert(
            @Param("key") String key,
            @Param("sourceCount") long sourceCount,
            @Param("destinationCount") long destinationCount,
            @Param("status") String status);
}
