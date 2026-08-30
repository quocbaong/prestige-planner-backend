package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.PaymentSetting;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface PaymentSettingsRepository extends JpaRepository<PaymentSetting, String> {
    List<PaymentSetting> findByOwnerOrderBySettingKey(String owner);

    default Map<String, String> findPaymentOwned() {
        Map<String, String> values = new LinkedHashMap<>();
        findByOwnerOrderBySettingKey("Payment").forEach(setting -> values.put(setting.getSettingKey(), setting.getSettingValue()));
        return values;
    }

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO payment_settings(setting_key,setting_value,owner,source_namespace,updated_at) "
            + "VALUES (:key,:value,'Payment',:sourceNamespace,now()) ON CONFLICT (setting_key) DO UPDATE "
            + "SET setting_value=excluded.setting_value,updated_at=now()", nativeQuery = true)
    int upsert(@Param("key") String key, @Param("value") String value, @Param("sourceNamespace") String sourceNamespace);

    default void saveSetting(String key, String value) {
        upsert(key, value, key.substring(0, key.indexOf('.')));
    }
}
