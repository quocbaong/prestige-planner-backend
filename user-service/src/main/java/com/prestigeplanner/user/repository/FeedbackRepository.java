package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.Feedback;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface FeedbackRepository
        extends JpaRepository<Feedback, UUID>, FeedbackRepositoryCustom {}
