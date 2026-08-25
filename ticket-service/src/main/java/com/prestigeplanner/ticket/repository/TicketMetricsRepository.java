package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.Ticket;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface TicketMetricsRepository extends JpaRepository<Ticket, UUID> {}
