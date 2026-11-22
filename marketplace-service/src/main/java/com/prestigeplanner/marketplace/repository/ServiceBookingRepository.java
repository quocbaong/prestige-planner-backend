package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ServiceBookingRepository extends JpaRepository<ServiceBooking, String> {
    @org.springframework.data.jpa.repository.Query("select count(b) from ServiceBooking b where b.organizerId = :userId and (b.status is null or b.status not in ('COMPLETED', 'CANCELLED'))")
    long countOpenByOrganizerId(@org.springframework.data.repository.query.Param("userId") String userId);

    @org.springframework.data.jpa.repository.Query("select count(b) from ServiceBooking b where b.vendorId = :userId and (b.status is null or b.status not in ('COMPLETED', 'CANCELLED'))")
    long countOpenByVendorId(@org.springframework.data.repository.query.Param("userId") String userId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.id = :id")
    java.util.Optional<ServiceBooking> findForUpdate(@org.springframework.data.repository.query.Param("id") String id);

    List<ServiceBooking> findByOrganizerIdOrderByCreatedAtDesc(String organizerId);

    List<ServiceBooking> findByVendorIdOrderByCreatedAtDesc(String vendorId);

    List<ServiceBooking> findByEventIdOrderByCreatedAtDesc(String eventId);

    List<ServiceBooking> findByStatusOrderByCreatedAtDesc(String status);

    List<ServiceBooking> findAllByOrderByCreatedAtDesc();
}
