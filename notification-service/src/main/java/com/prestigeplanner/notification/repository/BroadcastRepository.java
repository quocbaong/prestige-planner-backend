package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.BroadcastEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface BroadcastRepository extends JpaRepository<BroadcastEntity, UUID> {
    List<BroadcastEntity> findAllByOrderByCreatedAtDesc();
}
