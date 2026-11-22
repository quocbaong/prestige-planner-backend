package com.prestigeplanner.user.service.impl;

import com.prestigeplanner.user.dto.request.UpgradeRequestData;
import com.prestigeplanner.user.dto.response.UpgradeRequestResponse;
import com.prestigeplanner.user.entity.UpgradeRequest;
import com.prestigeplanner.user.kyc.UpgradeRequestValidator;
import com.prestigeplanner.user.notification.*;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.service.UpgradeRequestService;
import com.prestigeplanner.user.storage.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.time.Instant;
import java.util.*;

@Service
public class UpgradeRequestServiceImpl implements UpgradeRequestService {
    private final UpgradeRequestRepository requests;
    private final UserProfileRepository profiles;
    private final KycDocumentStorage storage;
    private final KycDocumentValidator documents;
    private final NotificationCommandWriter notifications;
    private final TransactionTemplate transactions;
    public UpgradeRequestServiceImpl(UpgradeRequestRepository requests, UserProfileRepository profiles, KycDocumentStorage storage,
            KycDocumentValidator documents, NotificationCommandWriter notifications, org.springframework.transaction.PlatformTransactionManager manager) {
        this.requests = requests; this.profiles = profiles; this.storage = storage; this.documents = documents;
        this.notifications = notifications; this.transactions = new TransactionTemplate(manager);
    }
    public UpgradeRequestResponse submit(UUID user, UpgradeRequestData data, MultipartFile document) {
        UpgradeRequestValidator.validate(data);
        documents.validate(Collections.singletonList(document));
        if (requests.existsByUserIdAndStatusIn(user, java.util.List.of("PENDING", "APPROVING"))) throw duplicate();
        UUID id = UUID.randomUUID();
        String key = store(user, id, document);
        try {
            return transactions.execute(status -> {
                cleanupOnRollback(key);
                UpgradeRequest r = UpgradeRequest.builder().id(id).userId(user).status("PENDING")
                        .documentKey(key).documentName(filename(document)).documentContentType(document.getContentType())
                        .documentSize(document.getSize()).build();
                apply(r, data);
                r = requests.saveAndFlush(r);
                notify(NotificationCommandTypes.UPGRADE_SUBMITTED, r);
                return UpgradeRequestResponse.from(r);
            });
        } catch (DataIntegrityViolationException ex) {
            if (uniqueViolation(ex)) throw duplicate();
            throw ex;
        }
    }
    public Optional<UpgradeRequestResponse> latest(UUID user) {
        return requests.findFirstByUserIdOrderByCreatedAtDesc(user).map(UpgradeRequestResponse::from);
    }
    public UpgradeRequestResponse edit(UUID user, UUID id, UpgradeRequestData data, MultipartFile document) {
        UpgradeRequestValidator.validate(data);
        if (document != null) documents.validate(List.of(document));
        UpgradeRequest initial = own(user, id);
        if (!"PENDING".equals(initial.getStatus())) throw processed();
        String newKey = document == null ? null : store(user, id, document);
        return transactions.execute(status -> {
            if (newKey != null) cleanupOnRollback(newKey);
            UpgradeRequest r = ownForUpdate(user, id);
            String oldKey = r.getDocumentKey();
            String key = newKey == null ? oldKey : newKey;
            String name = document == null ? r.getDocumentName() : filename(document);
            String type = document == null ? r.getDocumentContentType() : document.getContentType();
            long size = document == null ? r.getDocumentSize() : document.getSize();
            Instant now = Instant.now();
            int changed = requests.updatePendingFields(id, user, data.targetRole(), data.entityType(), data.legalName(),
                    blankToNull(data.taxCode()), blankToNull(data.representativeName()), data.phone(), data.address(), data.portfolioUrl(),
                    data.capability(), data.bankName(), data.bankAccountNumber(), data.bankAccountName(), key, name, type, size, now);
            if (changed == 0) throw processed();
            apply(r, data); r.setDocumentKey(key); r.setDocumentName(name); r.setDocumentContentType(type); r.setDocumentSize(size); r.setUpdatedAt(now);
            notify(NotificationCommandTypes.UPGRADE_UPDATED, r);
            if (newKey != null) deleteAfterCommit(oldKey);
            return UpgradeRequestResponse.from(r);
        });
    }
    public void withdraw(UUID user, UUID id) {
        transactions.executeWithoutResult(status -> {
            UpgradeRequest r = ownForUpdate(user, id);
            if (requests.withdrawPending(id, user, Instant.now()) == 0)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Hồ sơ đã được xử lý, không thể rút");
            notify(NotificationCommandTypes.UPGRADE_WITHDRAWN, r);
            deleteAfterCommit(r.getDocumentKey());
        });
    }
    private UpgradeRequest own(UUID user, UUID id) {
        return requests.findById(id).filter(r -> user.equals(r.getUserId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ"));
    }
    private UpgradeRequest ownForUpdate(UUID user, UUID id) {
        return requests.findOwnedForUpdate(id, user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ"));
    }
    private void notify(String type, UpgradeRequest r) {
        var profile = profiles.find(r.getUserId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng"));
        notifications.append(type, r.getId(), new NotificationCommandPayload(r.getId(), r.getUserId(), profile.getEmail(), profile.getFullName(), r.getTargetRole(), null, NotificationCommandTypes.UPGRADE_SUBMITTED.equals(type), true));
    }
    private String store(UUID user, UUID id, MultipartFile file) {
        String ext = switch (file.getContentType()) { case "application/pdf" -> "pdf"; case "image/jpeg" -> "jpg"; default -> "png"; };
        String key = "kyc/" + user + "/" + id + "/" + UUID.randomUUID() + "." + ext;
        try (var stream = file.getInputStream()) { storage.put(key, stream, file.getContentType(), file.getSize()); }
        catch (IOException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không thể đọc tài liệu xác minh", e); }
        return key;
    }
    private static String filename(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) return "document";
        name = name.replace('\\', '/'); name = name.substring(name.lastIndexOf('/') + 1);
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }
    private void cleanupOnRollback(String key) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { if (status != STATUS_COMMITTED) storage.delete(key); }
        });
    }
    private void deleteAfterCommit(String key) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { storage.delete(key); }
        });
    }
    private static void apply(UpgradeRequest r, UpgradeRequestData d) {
        r.setTargetRole(d.targetRole()); r.setEntityType(d.entityType()); r.setLegalName(d.legalName());
        r.setTaxCode(blankToNull(d.taxCode())); r.setRepresentativeName(blankToNull(d.representativeName()));
        r.setPhone(d.phone()); r.setAddress(d.address()); r.setPortfolioUrl(d.portfolioUrl()); r.setCapability(d.capability());
        r.setBankName(d.bankName()); r.setBankAccountNumber(d.bankAccountNumber()); r.setBankAccountName(d.bankAccountName());
    }
    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static ResponseStatusException duplicate() { return new ResponseStatusException(HttpStatus.CONFLICT, "Bạn đã có hồ sơ đang chờ duyệt"); }
    private static ResponseStatusException processed() { return new ResponseStatusException(HttpStatus.CONFLICT, "Hồ sơ đã được xử lý, không thể sửa"); }
    private static boolean uniqueViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) if (t instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) return true;
        return false;
    }
}
