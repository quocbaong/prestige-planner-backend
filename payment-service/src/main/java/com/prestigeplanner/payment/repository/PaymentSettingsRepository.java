package com.prestigeplanner.payment.repository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.Map;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentSettingsRepository {
    private final JdbcTemplate db;

    public PaymentSettingsRepository(JdbcTemplate db) {
        this.db = db;
    }

    public Map<String, String> findPaymentOwned() {
        Map<String, String> values = new LinkedHashMap<>();
        db.query("SELECT setting_key,setting_value FROM payment_settings WHERE owner='Payment' ORDER BY setting_key",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> values.put(rs.getString(1), rs.getString(2)));
        return values;
    }

    public void save(String key, String value) {
        db.update("INSERT INTO payment_settings(setting_key,setting_value,owner,source_namespace,updated_at) "
                        + "VALUES (?,?,'Payment',?,now()) ON CONFLICT (setting_key) DO UPDATE "
                        + "SET setting_value=excluded.setting_value,updated_at=now()",
                key, value, key.substring(0, key.indexOf('.')));
    }
}
