package com.nexus.aiops.api.dto;

import jakarta.validation.constraints.NotBlank;

public record InvestigateRequest(
        String title,
        @NotBlank(message = "query must not be blank")
        String query,
        String targetService,
        Integer lookbackMinutes
) {
}
