package com.prestigeplanner.user.kyc;

import com.prestigeplanner.user.dto.request.UpgradeRequestData;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.Set;

public final class UpgradeRequestValidator {
    private UpgradeRequestValidator() {}
    public static void validate(UpgradeRequestData d) {
        if (d == null || !Set.of("ORGANIZER", "VENDOR").contains(value(d.targetRole()))
                || !Set.of("BUSINESS", "HOUSEHOLD", "INDIVIDUAL").contains(value(d.entityType()))) fail("Vai trò hoặc loại chủ thể không hợp lệ");
        required(d.legalName(), 200); required(d.phone(), 20); required(d.address(), Integer.MAX_VALUE);
        required(d.bankName(), 100); required(d.bankAccountName(), 200);
        if (d.representativeName() != null && d.representativeName().length() > 200 || d.portfolioUrl() != null && d.portfolioUrl().length() > 500) fail("Thông tin vượt quá độ dài cho phép");
        String tax = value(d.taxCode()).trim();
        if ("INDIVIDUAL".equals(d.entityType())) {
            if (!tax.isEmpty()) fail("Cá nhân không được cung cấp mã số thuế");
        } else if (tax.isEmpty() || value(d.representativeName()).isBlank()) fail("Vui lòng cung cấp mã số thuế và người đại diện");
        if (!tax.isEmpty() && !tax.matches("[0-9]{10}(-[0-9]{3})?")) fail("Mã số thuế không hợp lệ");
        if (!value(d.bankAccountNumber()).matches("[0-9]{6,30}")) fail("Số tài khoản ngân hàng không hợp lệ");
        String bank = NameNormalizer.normalize(d.bankAccountName());
        if (!bank.equals(NameNormalizer.normalize(d.legalName())) && !("HOUSEHOLD".equals(d.entityType()) && bank.equals(NameNormalizer.normalize(d.representativeName())))) fail("Tên chủ tài khoản ngân hàng không khớp");
    }
    private static String value(String s) { return s == null ? "" : s; }
    private static void required(String s, int max) { if (s == null || s.isBlank() || s.length() > max) fail("Vui lòng cung cấp đầy đủ thông tin hợp lệ"); }
    private static void fail(String s) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, s); }
}
