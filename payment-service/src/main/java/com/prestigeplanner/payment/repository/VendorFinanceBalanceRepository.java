package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.VendorFinanceBalance;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.util.UUID;

@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface VendorFinanceBalanceRepository extends JpaRepository<VendorFinanceBalance, UUID> {
    @Modifying
    @Query(value = "INSERT INTO vendor_finance_balances(vendor_id,total_revenue,available_balance) "
            + "VALUES (:vendorId,:gross,:net) ON CONFLICT (vendor_id) DO UPDATE SET "
            + "total_revenue=vendor_finance_balances.total_revenue+:gross, "
            + "available_balance=vendor_finance_balances.available_balance+:net,calculated_at=now()", nativeQuery = true)
    int credit(@Param("vendorId") UUID vendorId,
               @Param("gross") BigDecimal gross,
               @Param("net") BigDecimal net);
    @Modifying
    @Query(value = "UPDATE vendor_finance_balances SET available_balance=available_balance-:amount,calculated_at=now() "
            + "WHERE vendor_id=:vendorId AND available_balance>=:amount", nativeQuery = true)
    int decrementIfSufficient(@Param("vendorId") UUID vendorId, @Param("amount") BigDecimal amount);

    @Modifying
    @Query(value = "UPDATE vendor_finance_balances SET available_balance=available_balance+:amount,calculated_at=now() "
            + "WHERE vendor_id=:vendorId", nativeQuery = true)
    int restoreAvailable(@Param("vendorId") UUID vendorId, @Param("amount") BigDecimal amount);
}
