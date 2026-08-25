package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.Registration;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface RegistrationRepository
        extends JpaRepository<Registration, UUID>, RegistrationRepositoryCustom {}
