package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.OrderIdempotency;
import com.prestigeplanner.order.entity.OrderIdempotencyId;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface OrderIdempotencyRepository
        extends JpaRepository<OrderIdempotency, OrderIdempotencyId> {}
