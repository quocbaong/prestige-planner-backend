package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.SecuritySetting;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SecuritySettingRepository extends JpaRepository<SecuritySetting, String> {}
