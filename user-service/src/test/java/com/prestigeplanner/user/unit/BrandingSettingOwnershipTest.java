package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.entity.BrandingSetting;
import com.prestigeplanner.user.repository.BrandingSettingRepository;
import com.prestigeplanner.user.service.BrandingSettingService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BrandingSettingOwnershipTest {
    @Test
    void onlyUserBrandingNamespaceCanBeWritten() {
        BrandingSettingRepository repository = mock(BrandingSettingRepository.class);
        BrandingSettingService service = new BrandingSettingService(repository);
        when(repository.findAll()).thenReturn(List.of(BrandingSetting.builder()
                .key("branding.primaryColor").value("#4f46e5").build()));

        service.update(Map.of(
                "branding.primaryColor", "#4f46e5",
                "branding.fontFamily", "Inter",
                "branding.logoUrl", "https://cdn.example.test/logo.png"), UUID.randomUUID());

        verify(repository, org.mockito.Mockito.times(3)).save(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> service.update(Map.of("security.sessionTimeout", "30"), UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not owned by User");
    }
}
