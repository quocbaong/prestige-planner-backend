package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceMedia;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ServiceMediaRepository extends JpaRepository<ServiceMedia, UUID> {
}
