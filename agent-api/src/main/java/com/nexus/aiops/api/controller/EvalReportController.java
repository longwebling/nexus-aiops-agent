package com.nexus.aiops.api.controller;

import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.repository.EvalReportReadRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Read-only REST APIs exposing automated evaluation batch reports and per-case outcomes.
 */
@RestController
@RequestMapping("/api/v1/eval")
@CrossOrigin(origins = "*")
public class EvalReportController {

    private final EvalReportReadRepository repository;

    public EvalReportController(EvalReportReadRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/reports")
    public ApiResponse<Map<String, Object>> listReports(
            @RequestParam(required = false) String variant,
            @RequestParam(required = false) String evalMode,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(repository.findReportsPaged(variant, evalMode, page, size));
    }

    @GetMapping("/reports/{runBatchId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getReportDetail(@PathVariable String runBatchId) {
        return repository.findReportDetail(runBatchId)
                .map(detail -> ResponseEntity.ok(ApiResponse.ok(detail)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.fail(404, "Eval report batch not found: " + runBatchId)));
    }
}
