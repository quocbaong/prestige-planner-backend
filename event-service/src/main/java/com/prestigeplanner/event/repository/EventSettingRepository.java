package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventSetting;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface EventSettingRepository extends JpaRepository<EventSetting, UUID> {}
