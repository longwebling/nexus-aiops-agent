package com.nexus.aiops.mcp.git;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.git.fixture.TargetGitFixtureInitializer;
import com.nexus.aiops.mcp.git.service.GitDiagnosticService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GitDiagnosticServiceTest {

    @TempDir
    Path tempRepoDir;

    @Test
    @SuppressWarnings("unchecked")
    void initializesFixtureRepoAndSupportsListDiffAndLine48Blame() {
        TargetGitFixtureInitializer.ensureFixtureRepo(tempRepoDir);
        GitDiagnosticService service = new GitDiagnosticService(tempRepoDir.toString());

        McpToolEnvelope<Map<String, Object>> commitsRes = service.listRecentCommits("target-demo-service", 120, null, 10);
        assertTrue(commitsRes.success());
        List<Map<String, Object>> commits = (List<Map<String, Object>>) commitsRes.data().get("commits");
        assertEquals(5, commits.size());

        String latestCommitId = String.valueOf(commits.get(0).get("commitId"));
        McpToolEnvelope<Map<String, Object>> diffRes = service.getCommitDiff("target-demo-service", latestCommitId, null, 120);
        assertTrue(diffRes.success());
        List<Map<String, Object>> diffs = (List<Map<String, Object>>) diffRes.data().get("diffs");
        assertTrue(String.valueOf(diffs.get(0).get("patchText")).contains("maxPageSize: 50000"));

        McpToolEnvelope<Map<String, Object>> blameRes = service.blameSourceLines(
                "target-demo-service",
                "src/main/java/com/nexus/aiops/target/service/PromoPriceCalculator.java",
                47, 49);
        assertTrue(blameRes.success());
        List<Map<String, Object>> lines = (List<Map<String, Object>>) blameRes.data().get("blamedLines");
        assertEquals(3, lines.size());
        Map<String, Object> line48 = lines.get(1);
        assertEquals(48, line48.get("lineNumber"));
        assertTrue(String.valueOf(line48.get("codeContent")).contains("coupon.getDiscountRate()"));
        assertEquals("charlie-dev", line48.get("author"));
        assertTrue(String.valueOf(line48.get("commitMessage")).contains("v2 vip coupon"));
    }
}
