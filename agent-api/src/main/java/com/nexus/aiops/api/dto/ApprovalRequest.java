package com.nexus.aiops.api.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.Map;

public record ApprovalRequest(
        Long approvalId,
        @NotBlank(message = "decision must not be blank") String decision,
        @NotBlank(message = "approver must not be blank") String approver,
        String comment,
        Map<String, Object> modifiedParams
) {
}
