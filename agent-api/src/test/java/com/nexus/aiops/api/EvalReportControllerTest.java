package com.nexus.aiops.api;

import com.nexus.aiops.api.controller.EvalReportController;
import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.repository.EvalReportReadRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvalReportControllerTest {

    @Test
    void listsPagedEvalReportsAndReturnsDetailOrNotFound() {
        EvalReportReadRepository repo = mock(EvalReportReadRepository.class);
        when(repo.findReportsPaged("MULTI_AGENT_COMPRESSED", "OFFLINE_REPLAY", 0, 20))
                .thenReturn(Map.of(
                        "items", List.of(Map.of("run_batch_id", "batch_001", "root_cause_accuracy", 92.5)),
                        "page", 0,
                        "size", 20,
                        "total", 1
                ));
        when(repo.findReportDetail("batch_001"))
                .thenReturn(Optional.of(Map.of(
                        "run_batch_id", "batch_001",
                        "architecture_variant", "MULTI_AGENT_COMPRESSED",
                        "categoryBreakdown", List.of(),
                        "caseResults", List.of()
                )));
        when(repo.findReportDetail("missing_batch"))
                .thenReturn(Optional.empty());

        EvalReportController controller = new EvalReportController(repo);

        ApiResponse<Map<String, Object>> listResp = controller.listReports("MULTI_AGENT_COMPRESSED", "OFFLINE_REPLAY", 0, 20);
        assertEquals(200, listResp.code());
        assertEquals(1, listResp.data().get("total"));

        ResponseEntity<ApiResponse<Map<String, Object>>> okDetail = controller.getReportDetail("batch_001");
        assertEquals(HttpStatus.OK, okDetail.getStatusCode());
        assertEquals("batch_001", okDetail.getBody().data().get("run_batch_id"));

        ResponseEntity<ApiResponse<Map<String, Object>>> notFound = controller.getReportDetail("missing_batch");
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
        assertEquals(404, notFound.getBody().code());
    }
}
