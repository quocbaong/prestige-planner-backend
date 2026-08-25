package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.TicketIssuance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface TicketIssuanceRepository extends JpaRepository<TicketIssuance, UUID> {}
