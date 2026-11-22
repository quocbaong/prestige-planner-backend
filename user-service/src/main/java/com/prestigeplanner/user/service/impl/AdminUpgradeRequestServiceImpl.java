package com.prestigeplanner.user.service.impl;

import com.prestigeplanner.user.client.AuthRoleClient;
import com.prestigeplanner.user.dto.response.AdminUpgradeRequestResponse;
import com.prestigeplanner.user.entity.UpgradeRequest;
import com.prestigeplanner.user.notification.*;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.service.AdminUpgradeRequestService;
import com.prestigeplanner.user.storage.KycDocumentStorage;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
public class AdminUpgradeRequestServiceImpl implements AdminUpgradeRequestService {
    private final UpgradeRequestRepository requests;
    private final UserProfileRepository profiles;
    private final KycDocumentStorage storage;
    private final AuthRoleClient auth;
    private final NotificationCommandWriter notifications;
    private final TransactionTemplate transactions;

    public AdminUpgradeRequestServiceImpl(UpgradeRequestRepository requests, UserProfileRepository profiles, KycDocumentStorage storage,
            AuthRoleClient auth, NotificationCommandWriter notifications, PlatformTransactionManager manager) {
        this.requests = requests; this.profiles = profiles; this.storage = storage; this.auth = auth; this.notifications = notifications;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public PageResult list(String status, int page, int size) {
        var result = requests.findAdminViews(status, PageRequest.of(page, size));
        return new PageResult(result.getContent().stream().map(AdminUpgradeRequestResponse::from).toList(), result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }
    public AdminUpgradeRequestResponse detail(UUID id) {
        return AdminUpgradeRequestResponse.from(requests.findAdminView(id).orElseThrow(AdminUpgradeRequestServiceImpl::notFound));
    }
    public Document document(UUID id) {
        UpgradeRequest request = requests.findById(id).orElseThrow(AdminUpgradeRequestServiceImpl::notFound);
        try { return new Document(storage.open(request.getDocumentKey()), request.getDocumentName()); }
        catch (NoSuchElementException ex) { throw notFound(); }
        catch (S3Exception ex) { if (ex.statusCode() == 404) throw notFound(); throw ex; }
    }
    public AdminUpgradeRequestResponse approve(UUID id, UUID reviewer, String authorization) {
        UpgradeRequest request = transactions.execute(tx -> {
            if (requests.beginApproval(id, reviewer, Instant.now()) == 0) throw conflict();
            return requests.findById(id).orElseThrow(AdminUpgradeRequestServiceImpl::notFound);
        });
        try { auth.grant(request.getUserId(), request.getTargetRole(), authorization); }
        catch (RuntimeException ex) {
            transactions.executeWithoutResult(tx -> {
                if (requests.revertApprovingToPending(id) != 1) throw new IllegalStateException("Cannot revert approval");
            });
            throw ex;
        }
        return transactions.execute(tx -> {
            if (requests.finishApproval(id) != 1) throw new IllegalStateException("Cannot finish approval");
            notifyApplicant(NotificationCommandTypes.UPGRADE_APPROVED, request, null);
            return detail(id);
        });
    }
    public AdminUpgradeRequestResponse reject(UUID id, UUID reviewer, String note) {
        if (note == null || note.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng nhập lý do từ chối");
        return transactions.execute(tx -> {
            if (requests.rejectPending(id, reviewer, note.trim(), Instant.now()) == 0) throw conflict();
            UpgradeRequest request = requests.findById(id).orElseThrow(AdminUpgradeRequestServiceImpl::notFound);
            notifyApplicant(NotificationCommandTypes.UPGRADE_REJECTED, request, note.trim());
            return detail(id);
        });
    }
    private void notifyApplicant(String type, UpgradeRequest request, String note) {
        var profile = profiles.find(request.getUserId()).orElseThrow(AdminUpgradeRequestServiceImpl::notFound);
        notifications.append(type, request.getId(), new NotificationCommandPayload(request.getId(), request.getUserId(), profile.getEmail(), profile.getFullName(), request.getTargetRole(), note, true, false));
    }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ"); }
    private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT, "Hồ sơ không còn ở trạng thái chờ duyệt"); }
}
