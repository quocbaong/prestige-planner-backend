package com.prestigeplanner.user.service;
import com.prestigeplanner.user.dto.request.UpgradeRequestData;
import com.prestigeplanner.user.dto.response.UpgradeRequestResponse;
import org.springframework.web.multipart.MultipartFile;
import java.util.Optional;
import java.util.UUID;
public interface UpgradeRequestService {
    UpgradeRequestResponse submit(UUID user, UpgradeRequestData data, MultipartFile document);
    Optional<UpgradeRequestResponse> latest(UUID user);
    UpgradeRequestResponse edit(UUID user, UUID id, UpgradeRequestData data, MultipartFile document);
    void withdraw(UUID user, UUID id);
}
