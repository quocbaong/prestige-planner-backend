package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.VendorChatMetrics;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VendorChatMetricsRepository extends JpaRepository<VendorChatMetrics, String> {
    @Modifying
    @Query(value = """
        INSERT INTO vendor_chat_metrics(vendor_id, version, response_rate, avg_response_minutes)
        VALUES (:vendorId, :version, :rate, :average)
        ON CONFLICT (vendor_id) DO UPDATE SET version=EXCLUDED.version,
          response_rate=EXCLUDED.response_rate, avg_response_minutes=EXCLUDED.avg_response_minutes
        WHERE vendor_chat_metrics.version < EXCLUDED.version
        """, nativeQuery = true)
    int updateIfNewer(@Param("vendorId") String vendorId, @Param("version") long version,
                      @Param("rate") double rate, @Param("average") Integer average);
}
