package com.prestigeplanner.user.service;
import com.prestigeplanner.user.client.ObligationsClient;
import com.prestigeplanner.user.dto.response.RoleRevocationResponse;
import java.util.*;
public interface RoleRevocationService {
    RoleRevocationResponse submit(UUID user, String role, String reason);
    Optional<RoleRevocationResponse> latest(UUID user);
    void withdraw(UUID user, UUID id);
    PageResult list(String status, int page, int size);
    RoleRevocationResponse detail(UUID id);
    ObligationsClient.Result obligations(UUID id);
    RoleRevocationResponse approve(UUID id, UUID reviewer, String authorization);
    RoleRevocationResponse reject(UUID id, UUID reviewer, String note);
    record PageResult(List<RoleRevocationResponse> content, int page, int size, long totalElements, int totalPages) {}
    class Blocked extends RuntimeException {
        private final ObligationsClient.Result result;
        public Blocked(ObligationsClient.Result result) { this.result = result; }
        public ObligationsClient.Result result() { return result; }
    }
}
