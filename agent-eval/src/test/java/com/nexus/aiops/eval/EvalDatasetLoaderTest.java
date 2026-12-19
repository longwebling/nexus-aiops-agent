package com.nexus.aiops.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.eval.dataset.EvalDatasetLoader;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.EvalCaseCategory;
import com.nexus.aiops.eval.replay.SnapshotReplayToolCallbackProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EvalDatasetLoaderTest {

    private final EvalDatasetLoader loader = new EvalDatasetLoader(
            new ObjectMapper().registerModule(new JavaTimeModule()));

    @Test
    void loadsExactFortyStratifiedCasesWithValidCanonicalTools() {
        List<EvalCase> all = loader.loadAll();
        assertEquals(40, all.size(), "Dataset must contain exactly 40 cases");

        Set<String> uniqueIds = all.stream().map(EvalCase::caseId).collect(Collectors.toSet());
        assertEquals(40, uniqueIds.size(), "All caseIds must be unique");

        Map<EvalCaseCategory, Long> counts = all.stream()
                .collect(Collectors.groupingBy(EvalCase::caseCategory, Collectors.counting()));
        assertEquals(16L, counts.get(EvalCaseCategory.SINGLE_CAUSE));
        assertEquals(10L, counts.get(EvalCaseCategory.COMPOUND_CAUSE));
        assertEquals(8L, counts.get(EvalCaseCategory.NOISE_INTERFERENCE));
        assertEquals(6L, counts.get(EvalCaseCategory.GATEWAY_FAULT));

        Set<String> canonical = SnapshotReplayToolCallbackProvider.CANONICAL_READ_ONLY_TOOLS;
        for (EvalCase c : all) {
            assertNotNull(c.groundTruth(), "Ground truth required for " + c.caseId());
            assertNotNull(c.groundTruth().expectedRootCauseCategory(), "Expected category required for " + c.caseId());
            assertFalse(c.groundTruth().expectedTools().isEmpty(), "Expected tools non-empty for " + c.caseId());
            for (String tool : c.groundTruth().expectedTools()) {
                assertTrue(canonical.contains(tool),
                        "Unknown expectedTool '" + tool + "' in case " + c.caseId());
            }
            for (String fixtureTool : c.mcpFixtures().keySet()) {
                assertTrue(canonical.contains(fixtureTool),
                        "Unknown mcpFixture key '" + fixtureTool + "' in case " + c.caseId());
            }
        }
    }

    @Test
    void loadsBalancedStratifiedSampleOfEightCases() {
        List<EvalCase> sample = loader.loadStratified(8);
        assertEquals(8, sample.size());

        Map<EvalCaseCategory, Long> counts = sample.stream()
                .collect(Collectors.groupingBy(EvalCase::caseCategory, Collectors.counting()));
        assertEquals(2L, counts.get(EvalCaseCategory.SINGLE_CAUSE));
        assertEquals(2L, counts.get(EvalCaseCategory.COMPOUND_CAUSE));
        assertEquals(2L, counts.get(EvalCaseCategory.NOISE_INTERFERENCE));
        assertEquals(2L, counts.get(EvalCaseCategory.GATEWAY_FAULT));
    }
}
