package com.prestigeplanner.notification.repository;

import com.prestigeplanner.notification.entity.EmailDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface EmailDeliveryRepository extends JpaRepository<EmailDelivery, UUID> {
    Optional<EmailDelivery> findByDedupeKey(String dedupeKey);
}
