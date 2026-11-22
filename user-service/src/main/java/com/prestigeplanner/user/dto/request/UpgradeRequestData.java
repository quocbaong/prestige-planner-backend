package com.prestigeplanner.user.dto.request;

public record UpgradeRequestData(String targetRole, String entityType, String legalName, String taxCode,
        String representativeName, String phone, String address, String portfolioUrl, String capability,
        String bankName, String bankAccountNumber, String bankAccountName) {}
