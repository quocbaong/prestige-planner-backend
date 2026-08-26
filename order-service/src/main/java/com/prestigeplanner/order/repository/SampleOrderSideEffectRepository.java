package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.SampleOrderSideEffect;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface SampleOrderSideEffectRepository extends JpaRepository<SampleOrderSideEffect, UUID> {}
