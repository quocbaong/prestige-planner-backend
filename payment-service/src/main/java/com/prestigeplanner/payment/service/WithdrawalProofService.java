package com.prestigeplanner.payment.service;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class WithdrawalProofService {
    private static final long MAX_SIZE = 5L * 1024 * 1024;
    private final JdbcTemplate jdbc;

    public WithdrawalProofService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public void upload(UUID withdrawalId, UUID adminId, MultipartFile file) throws IOException {
        byte[] content = readProof(file);
        String type = detectType(content);
        lockWithdrawal(withdrawalId);
        int inserted = jdbc.update("INSERT INTO withdrawal_proofs(withdrawal_id, content_type, content, uploaded_by) "
                + "VALUES (?, ?, ?, ?) ON CONFLICT (withdrawal_id) DO NOTHING", withdrawalId, type, content, adminId);
        if (inserted == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Proof already exists");
    }

    @Transactional
    public void replace(UUID withdrawalId, UUID adminId, MultipartFile file, String reason, int expectedVersion)
            throws IOException {
        if (reason == null || reason.isBlank() || reason.trim().length() > 500 || expectedVersion < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Replacement reason and a valid version are required");
        }
        byte[] content = readProof(file);
        String type = detectType(content);
        lockWithdrawal(withdrawalId);
        var versions = jdbc.query("SELECT version FROM withdrawal_proofs WHERE withdrawal_id = ?",
                (rs, row) -> rs.getInt(1), withdrawalId);
        if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Proof not found");
        if (versions.get(0) != expectedVersion) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Proof has changed; reload before replacing it");
        }
        jdbc.update("INSERT INTO withdrawal_proof_history "
                        + "(withdrawal_id, version, content_type, content, uploaded_by, uploaded_at, reason) "
                        + "SELECT withdrawal_id, version, content_type, content, uploaded_by, uploaded_at, reason "
                        + "FROM withdrawal_proofs WHERE withdrawal_id = ?", withdrawalId);
        jdbc.update("UPDATE withdrawal_proofs SET content_type = ?, content = ?, uploaded_by = ?, "
                        + "uploaded_at = now(), reason = ?, version = version + 1 WHERE withdrawal_id = ?",
                type, content, adminId, reason.trim(), withdrawalId);
    }

    private static byte[] readProof(MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > MAX_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Proof must be between 1 byte and 5 MB");
        }
        return file.getBytes();
    }

    private void lockWithdrawal(UUID withdrawalId) {
        var rows = jdbc.query("SELECT status FROM withdrawal_requests WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getString(1), withdrawalId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Withdrawal not found");
        if ("REJECTED".equals(rows.get(0))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot attach proof to a rejected withdrawal");
        }
    }

    @Transactional(readOnly = true)
    public List<ProofVersion> history(UUID withdrawalId) {
        List<ProofVersion> versions = jdbc.query("SELECT version, content_type, uploaded_by, uploaded_at, reason, "
                        + "false AS is_current FROM withdrawal_proof_history WHERE withdrawal_id = ? UNION ALL "
                        + "SELECT version, content_type, uploaded_by, uploaded_at, reason, true AS is_current "
                        + "FROM withdrawal_proofs WHERE withdrawal_id = ? ORDER BY version DESC",
                (rs, row) -> new ProofVersion(rs.getInt("version"), rs.getString("content_type"),
                        rs.getObject("uploaded_by", UUID.class), rs.getTimestamp("uploaded_at").toInstant(),
                        rs.getString("reason"), rs.getBoolean("is_current")), withdrawalId, withdrawalId);
        if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Proof not found");
        return versions;
    }

    @Transactional(readOnly = true)
    public Proof getVersion(UUID withdrawalId, int version) {
        if (version < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid proof version");
        return jdbc.query("SELECT content_type, content FROM withdrawal_proof_history WHERE withdrawal_id = ? AND version = ? "
                        + "UNION ALL SELECT content_type, content FROM withdrawal_proofs WHERE withdrawal_id = ? AND version = ?",
                (rs, row) -> new Proof(rs.getString(1), rs.getBytes(2)), withdrawalId, version, withdrawalId, version)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Proof version not found"));
    }

    @Transactional(readOnly = true)
    public Proof get(UUID withdrawalId, UUID organizerId) {
        return get(withdrawalId, organizerId, "ORGANIZER");
    }

    @Transactional(readOnly = true)
    public Proof get(UUID withdrawalId, UUID organizerId, String payeeType) {
        String sql = "SELECT p.content_type, p.content FROM withdrawal_proofs p "
                + "JOIN withdrawal_requests w ON w.id = p.withdrawal_id WHERE w.id = ?";
        Object[] params = organizerId == null ? new Object[]{withdrawalId} : new Object[]{withdrawalId, organizerId, payeeType};
        if (organizerId != null) sql += " AND w.organizer_id = ? AND w.status = 'COMPLETED' AND w.payee_type = ?";
        return jdbc.query(sql, (rs, row) -> new Proof(rs.getString(1), rs.getBytes(2)), params).stream()
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Proof not found"));
    }

    private static String detectType(byte[] bytes) {
        if (startsWith(bytes, new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a})) return "image/png";
        if (startsWith(bytes, new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff})) return "image/jpeg";
        if (startsWith(bytes, new byte[]{0x25, 0x50, 0x44, 0x46, 0x2d})) return "application/pdf";
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Proof must be a PNG, JPEG or PDF file");
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(Arrays.copyOf(bytes, prefix.length), prefix);
    }

    public record Proof(String contentType, byte[] content) {}
    public record ProofVersion(int version, String contentType, UUID uploadedBy, Instant uploadedAt,
                               String reason, boolean current) {}
}
