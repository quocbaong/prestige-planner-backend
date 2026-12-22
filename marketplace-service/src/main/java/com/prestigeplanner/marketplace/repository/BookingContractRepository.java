package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.BookingContract;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookingContractRepository extends JpaRepository<BookingContract, String> {
}
