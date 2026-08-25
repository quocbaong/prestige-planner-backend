package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.QrCode;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface QrCodeRepository extends JpaRepository<QrCode, UUID> {}
