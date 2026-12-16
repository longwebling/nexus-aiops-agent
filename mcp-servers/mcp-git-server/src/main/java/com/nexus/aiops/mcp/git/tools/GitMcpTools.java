package com.nexus.aiops.mcp.git.tools;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.git.service.GitDiagnosticService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class GitMcpTools {

    private final GitDiagnosticService gitDiagnosticService;

    public GitMcpTools(GitDiagnosticService gitDiagnosticService) {
        this.gitDiagnosticService = gitDiagnosticService;
    }

    @Tool(name = "list_recent_commits",
          description = "[READ_ONLY] List recent Git commits within the given lookback window and optional path prefix.")
    public McpToolEnvelope<Map<String, Object>> listRecentCommits(
            @ToolParam(required = false, description = "Repository name (default: target-demo-service)") String repoName,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 120)") Integer sinceMinutes,
            @ToolParam(required = false, description = "Optional path prefix filter, e.g. config/ or src/") String pathPrefix,
            @ToolParam(required = false, description = "Maximum commits to return (default: 10)") Integer limit
    ) {
        return gitDiagnosticService.listRecentCommits(repoName, sinceMinutes, pathPrefix, limit);
    }

    @Tool(name = "get_commit_diff",
          description = "[READ_ONLY] Fetch unified code/config diff for a specific commitId with line-count truncation.")
    public McpToolEnvelope<Map<String, Object>> getCommitDiff(
            @ToolParam(required = false, description = "Repository name (default: target-demo-service)") String repoName,
            @ToolParam(description = "Full or short Git commit SHA") String commitId,
            @ToolParam(required = false, description = "Optional substring filter on file path") String fileFilter,
            @ToolParam(required = false, description = "Max diff lines to return (default: 120, max: 150)") Integer maxDiffLines
    ) {
        return gitDiagnosticService.getCommitDiff(repoName, commitId, fileFilter, maxDiffLines);
    }

    @Tool(name = "blame_source_lines",
          description = "[READ_ONLY] Run git blame on a source file line range extracted from an exception stack trace to identify the responsible commit and author.")
    public McpToolEnvelope<Map<String, Object>> blameSourceLines(
            @ToolParam(required = false, description = "Repository name (default: target-demo-service)") String repoName,
            @ToolParam(description = "Relative source file path, e.g. src/main/java/com/nexus/aiops/target/service/PromoPriceCalculator.java") String filePath,
            @ToolParam(description = "1-based start line number") Integer startLine,
            @ToolParam(description = "1-based end line number") Integer endLine
    ) {
        return gitDiagnosticService.blameSourceLines(repoName, filePath, startLine, endLine);
    }

    @Configuration
    static class GitToolRegistrationConfig {
        @Bean
        ToolCallbackProvider gitToolCallbackProvider(GitMcpTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }
}
