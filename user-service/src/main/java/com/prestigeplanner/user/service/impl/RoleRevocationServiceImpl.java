package com.prestigeplanner.user.service.impl;
import com.prestigeplanner.user.client.*;
import com.prestigeplanner.user.dto.response.RoleRevocationResponse;
import com.prestigeplanner.user.entity.RoleRevocationRequest;
import com.prestigeplanner.user.notification.*;
import com.prestigeplanner.user.repository.*;
import com.prestigeplanner.user.service.RoleRevocationService;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RoleRevocationServiceImpl implements RoleRevocationService {
    private final RoleRevocationRequestRepository requests;
    private final UserProfileRepository profiles;
    private final ObligationsClient obligations;
    private final AuthRoleClient auth;
    private final NotificationCommandWriter notifications;
    private final TransactionTemplate tx;
    public RoleRevocationServiceImpl(RoleRevocationRequestRepository requests, UserProfileRepository profiles, ObligationsClient obligations,
            AuthRoleClient auth, NotificationCommandWriter notifications, PlatformTransactionManager manager) {
        this.requests=requests; this.profiles=profiles; this.obligations=obligations; this.auth=auth; this.notifications=notifications;
        tx=new TransactionTemplate(manager); tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public RoleRevocationResponse submit(UUID user, String role, String reason) {
        if (reason == null || reason.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Vui lòng nhập lý do");
        if (requests.existsByUserIdAndStatusIn(user, java.util.List.of("PENDING", "APPROVING"))) throw conflict();
        try { return tx.execute(t -> {
            var r=RoleRevocationRequest.builder().id(UUID.randomUUID()).userId(user).currentRole(role).reason(reason.trim()).status("PENDING").build();
            r = requests.saveAndFlush(r); notify(NotificationCommandTypes.REVOCATION_SUBMITTED, r, null); return response(r);
        }); } catch (DataIntegrityViolationException ex) {
            for (Throwable cause=ex; cause != null; cause=cause.getCause())
                if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) throw conflict();
            throw ex;
        }
    }
    public Optional<RoleRevocationResponse> latest(UUID user) { return requests.findFirstByUserIdOrderByCreatedAtDesc(user).map(this::response); }
    public void withdraw(UUID user, UUID id) { tx.executeWithoutResult(t -> {
        var r = requests.findById(id).filter(x -> user.equals(x.getUserId())).orElseThrow(RoleRevocationServiceImpl::conflict);
        if (requests.withdrawPending(id, user, Instant.now()) != 1) throw conflict();
        notify(NotificationCommandTypes.REVOCATION_WITHDRAWN, r, null);
    }); }
    public PageResult list(String status, int page, int size) {
        var pageable=PageRequest.of(page,size,Sort.by("createdAt","id"));
        var result=status == null || status.isBlank() ? requests.findAll(pageable) : requests.findByStatus(status, pageable);
        return new PageResult(result.getContent().stream().map(this::response).toList(), result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }
    public RoleRevocationResponse detail(UUID id) { return response(find(id)); }
    public ObligationsClient.Result obligations(UUID id) { var r=find(id); return obligations.check(r.getUserId(),r.getCurrentRole()); }
    public RoleRevocationResponse approve(UUID id, UUID reviewer, String authorization) {
        var r=find(id);
        if (!"PENDING".equals(r.getStatus())) throw conflict();
        var checked=obligations.check(r.getUserId(),r.getCurrentRole());
        if (!checked.clear()) throw new Blocked(checked);
        tx.executeWithoutResult(t -> { if (requests.beginApproval(id,reviewer,Instant.now()) != 1) throw conflict(); });
        try { auth.revoke(r.getUserId(), authorization); }
        catch (RuntimeException ex) {
            tx.executeWithoutResult(t -> { if (requests.revertApprovingToPending(id) != 1) throw new IllegalStateException("Cannot revert approval"); });
            throw ex;
        }
        return tx.execute(t -> { if (requests.finishApproval(id) != 1) throw new IllegalStateException("Cannot finish approval"); notify(NotificationCommandTypes.REVOCATION_APPROVED,r,null); return detail(id); });
    }
    public RoleRevocationResponse reject(UUID id, UUID reviewer, String note) {
        if (note == null || note.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Vui lòng nhập lý do từ chối");
        return tx.execute(t -> {
            if (requests.rejectPending(id,reviewer,note.trim(),Instant.now()) != 1) throw conflict();
            var r=find(id); notify(NotificationCommandTypes.REVOCATION_REJECTED,r,note.trim()); return response(r);
        });
    }
    private RoleRevocationRequest find(UUID id) { return requests.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Không tìm thấy yêu cầu")); }
    private RoleRevocationResponse response(RoleRevocationRequest r) { return RoleRevocationResponse.from(r, profiles.find(r.getUserId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Không tìm thấy người dùng")).getEmail()); }
    private void notify(String type, RoleRevocationRequest r, String note) {
        var p=profiles.find(r.getUserId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Không tìm thấy người dùng"));
        notifications.append(type,r.getId(),new NotificationCommandPayload(r.getId(),r.getUserId(),p.getEmail(),p.getFullName(),r.getCurrentRole(),note,!NotificationCommandTypes.REVOCATION_WITHDRAWN.equals(type),NotificationCommandTypes.REVOCATION_SUBMITTED.equals(type) || NotificationCommandTypes.REVOCATION_WITHDRAWN.equals(type)));
    }
    private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT,"Yêu cầu không còn ở trạng thái chờ duyệt"); }
}
