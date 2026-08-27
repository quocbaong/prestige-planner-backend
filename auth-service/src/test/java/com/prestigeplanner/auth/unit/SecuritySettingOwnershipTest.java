package com.prestigeplanner.auth.unit;

import com.prestigeplanner.auth.entity.SecuritySetting;
import com.prestigeplanner.auth.repository.SecuritySettingRepository;
import com.prestigeplanner.auth.service.SecuritySettingService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SecuritySettingOwnershipTest {
    @Test
    void onlyAuthNamespaceCanBeWritten() {
        SecuritySettingRepository repository = mock(SecuritySettingRepository.class);
        SecuritySettingService service = new SecuritySettingService(repository);
        when(repository.findAll()).thenReturn(List.of(SecuritySetting.builder()
                .key("security.sessionTimeout").value("30").build()));

        service.update(Map.of(
                "security.twoFactorEnabled", "true",
                "security.sessionTimeout", "30",
                "security.minPasswordLength", "12+ characters"), UUID.randomUUID());

        verify(repository, org.mockito.Mockito.times(3)).save(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> service.update(Map.of("branding.logoUrl", "https://example.test/logo"), UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not owned by Auth");
    }
}
