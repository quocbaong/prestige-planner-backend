package com.prestigeplanner.marketplace.service;
import com.prestigeplanner.marketplace.entity.MarketplaceSetting;
import com.prestigeplanner.marketplace.repository.MarketplaceSettingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.Map;
@Service
public class MarketplaceSettingsService {
    public static final String KEY = "marketplace.acceptanceWindowHours";
    private final MarketplaceSettingRepository settings;
    public MarketplaceSettingsService(MarketplaceSettingRepository settings) { this.settings = settings; }
    public int windowHours() { return settings.findById(KEY).map(s -> Integer.parseInt(s.getValue())).orElse(72); }
    public Map<String,String> get() { return Map.of(KEY, String.valueOf(windowHours())); }
    public Map<String,String> put(Map<String,String> values, String actor) {
        if (values == null || values.size() != 1 || !values.containsKey(KEY)) throw bad();
        String value = values.get(KEY);
        int hours;
        try { if (value == null || !value.matches("[0-9]+")) throw bad(); hours = Integer.parseInt(value); }
        catch (NumberFormatException ex) { throw bad(); }
        if (hours < 1 || hours > 720) throw bad();
        MarketplaceSetting setting = settings.findById(KEY).orElseGet(MarketplaceSetting::new);
        setting.setKey(KEY); setting.setValue(String.valueOf(hours)); setting.setUpdatedAt(Instant.now()); setting.setUpdatedBy(actor);
        settings.save(setting); return Map.of(KEY, String.valueOf(hours));
    }
    private ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thời gian nghiệm thu phải là số nguyên từ 1 đến 720 giờ và không được có khóa không hợp lệ"); }
}
