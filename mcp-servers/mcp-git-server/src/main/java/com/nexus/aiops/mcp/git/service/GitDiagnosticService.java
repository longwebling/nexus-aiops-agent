package com.nexus.aiops.mcp.git.service;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.common.RiskLevel;
import org.eclipse.jgit.api.BlameCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.blame.BlameResult;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class GitDiagnosticService {

    private static final String SERVER_NAME = "mcp-git-server";
    private final Path repoDir;

    public GitDiagnosticService(@Value("${nexus.mcp.git-repo-dir:./runtime-data/target-git-repo}") String repoDirPath) {
        this.repoDir = Path.of(repoDirPath);
    }

    public McpToolEnvelope<Map<String, Object>> listRecentCommits(
            String repoName, Integer sinceMinutes, String pathPrefix, Integer limit
    ) {
        int win = Math.max(1, sinceMinutes == null ? 120 : sinceMinutes);
        int maxCount = Math.max(1, Math.min(limit == null ? 10 : limit, 30));
        Instant cutoff = Instant.now().minus(win, ChronoUnit.MINUTES);
        String cleanPrefix = normalizePath(pathPrefix);

        try (Git git = Git.open(repoDir.toFile())) {
            Repository repo = git.getRepository();
            var logCmd = git.log().setMaxCount(50);
            if (cleanPrefix != null && !cleanPrefix.isBlank()) {
                logCmd.addPath(cleanPrefix);
            }

            List<Map<String, Object>> commits = new ArrayList<>();
            for (RevCommit commit : logCmd.call()) {
                Instant committedAt = Instant.ofEpochSecond(commit.getCommitTime());
                if (committedAt.isBefore(cutoff)) {
                    continue;
                }
                List<String> changedFiles = extractChangedFiles(repo, commit);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("commitId", commit.getName());
                item.put("shortId", commit.getName().substring(0, 7));
                item.put("author", commit.getAuthorIdent().getName());
                item.put("committedAt", committedAt.toString());
                item.put("message", commit.getShortMessage());
                item.put("changedFiles", changedFiles);
                commits.add(item);
                if (commits.size() >= maxCount) {
                    break;
                }
            }

            Map<String, Object> data = Map.of(
                    "repoName", (repoName == null || repoName.isBlank()) ? "target-demo-service" : repoName,
                    "sinceMinutes", win,
                    "commitCount", commits.size(),
                    "commits", commits
            );
            String summary = String.format("在最近 %d 分钟内检索到 %d 条 Git 提交记录", win, commits.size());
            return McpToolEnvelope.ok(SERVER_NAME, "list_recent_commits", RiskLevel.READ_ONLY, summary, data);
        } catch (Exception e) {
            return McpToolEnvelope.fail(SERVER_NAME, "list_recent_commits", RiskLevel.READ_ONLY,
                    "Failed to list commits: " + e.getMessage());
        }
    }

    public McpToolEnvelope<Map<String, Object>> getCommitDiff(
            String repoName, String commitId, String fileFilter, Integer maxDiffLines
    ) {
        if (commitId == null || commitId.isBlank()) {
            return McpToolEnvelope.fail(SERVER_NAME, "get_commit_diff", RiskLevel.READ_ONLY, "commitId is required");
        }
        int lineCap = Math.max(10, Math.min(maxDiffLines == null ? 120 : maxDiffLines, 150));
        String cleanFilter = normalizePath(fileFilter);

        try (Git git = Git.open(repoDir.toFile())) {
            Repository repo = git.getRepository();
            ObjectId oid = repo.resolve(commitId);
            if (oid == null) {
                return McpToolEnvelope.fail(SERVER_NAME, "get_commit_diff", RiskLevel.READ_ONLY,
                        "Commit not found: " + commitId);
            }

            try (RevWalk revWalk = new RevWalk(repo)) {
                RevCommit commit = revWalk.parseCommit(oid);
                RevCommit parent = commit.getParentCount() > 0 ? revWalk.parseCommit(commit.getParent(0).getId()) : null;

                AbstractTreeIterator oldTree = parent == null ? new EmptyTreeIterator() : prepareTreeParser(repo, parent);
                AbstractTreeIterator newTree = prepareTreeParser(repo, commit);

                List<Map<String, Object>> diffs = new ArrayList<>();
                int usedLines = 0;
                boolean truncated = false;

                try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
                     DiffFormatter formatter = new DiffFormatter(baos)) {
                    formatter.setRepository(repo);
                    List<DiffEntry> entries = formatter.scan(oldTree, newTree);
                    for (DiffEntry entry : entries) {
                        String path = entry.getChangeType() == DiffEntry.ChangeType.DELETE
                                ? entry.getOldPath() : entry.getNewPath();
                        if (cleanFilter != null && !cleanFilter.isBlank() && !path.contains(cleanFilter)) {
                            continue;
                        }
                        if (usedLines >= lineCap) {
                            truncated = true;
                            break;
                        }
                        baos.reset();
                        formatter.format(entry);
                        String rawPatch = baos.toString(StandardCharsets.UTF_8);
                        String[] patchLines = rawPatch.split("\r?\n");
                        int remaining = lineCap - usedLines;
                        String patchText;
                        if (patchLines.length > remaining) {
                            patchText = String.join("\n", Arrays.copyOfRange(patchLines, 0, remaining))
                                    + "\n... [DIFF TRUNCATED at " + lineCap + " lines]";
                            usedLines = lineCap;
                            truncated = true;
                        } else {
                            patchText = rawPatch.trim();
                            usedLines += patchLines.length;
                        }
                        diffs.add(Map.of(
                                "filePath", path,
                                "changeType", entry.getChangeType().name(),
                                "patchText", patchText
                        ));
                    }
                }

                Map<String, Object> data = Map.of(
                        "commitId", commit.getName(),
                        "author", commit.getAuthorIdent().getName(),
                        "message", commit.getFullMessage().trim(),
                        "committedAt", Instant.ofEpochSecond(commit.getCommitTime()).toString(),
                        "diffs", diffs
                );
                String summary = String.format("Commit %s (%s) 共变更 %d 个文件",
                        commit.getName().substring(0, 7), commit.getShortMessage(), diffs.size());
                return McpToolEnvelope.ok(SERVER_NAME, "get_commit_diff", RiskLevel.READ_ONLY, truncated, summary, data);
            }
        } catch (Exception e) {
            return McpToolEnvelope.fail(SERVER_NAME, "get_commit_diff", RiskLevel.READ_ONLY,
                    "Failed to compute commit diff: " + e.getMessage());
        }
    }

    public McpToolEnvelope<Map<String, Object>> blameSourceLines(
            String repoName, String filePath, Integer startLine, Integer endLine
    ) {
        String cleanPath = normalizePath(filePath);
        if (cleanPath == null || cleanPath.isBlank()) {
            return McpToolEnvelope.fail(SERVER_NAME, "blame_source_lines", RiskLevel.READ_ONLY, "filePath is required");
        }
        int start = Math.max(1, startLine == null ? 1 : startLine);
        int end = Math.max(start, endLine == null ? start : endLine);

        try (Git git = Git.open(repoDir.toFile())) {
            BlameCommand blameCmd = git.blame().setFilePath(cleanPath);
            BlameResult result = blameCmd.call();
            if (result == null) {
                return McpToolEnvelope.fail(SERVER_NAME, "blame_source_lines", RiskLevel.READ_ONLY,
                        "File not tracked in repository: " + cleanPath);
            }

            int totalLines = result.getResultContents().size();
            int actualEnd = Math.min(end, totalLines);
            List<Map<String, Object>> blamedLines = new ArrayList<>();
            for (int lineNum = start; lineNum <= actualEnd; lineNum++) {
                int idx = lineNum - 1;
                RevCommit commit = result.getSourceCommit(idx);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("lineNumber", lineNum);
                row.put("codeContent", result.getResultContents().getString(idx));
                row.put("lastCommitId", commit.getName());
                row.put("shortCommitId", commit.getName().substring(0, 7));
                row.put("author", commit.getAuthorIdent().getName());
                row.put("committedAt", Instant.ofEpochSecond(commit.getCommitTime()).toString());
                row.put("commitMessage", commit.getShortMessage());
                blamedLines.add(row);
            }

            Map<String, Object> data = Map.of(
                    "filePath", cleanPath,
                    "startLine", start,
                    "endLine", actualEnd,
                    "blamedLines", blamedLines
            );
            String summary = String.format("已反查 %s 第 %d~%d 行代码变更归属（共 %d 行）",
                    cleanPath, start, actualEnd, blamedLines.size());
            return McpToolEnvelope.ok(SERVER_NAME, "blame_source_lines", RiskLevel.READ_ONLY, summary, data);
        } catch (Exception e) {
            return McpToolEnvelope.fail(SERVER_NAME, "blame_source_lines", RiskLevel.READ_ONLY,
                    "Failed to run git blame: " + e.getMessage());
        }
    }

    private static List<String> extractChangedFiles(Repository repo, RevCommit commit) throws Exception {
        try (RevWalk rw = new RevWalk(repo)) {
            RevCommit parent = commit.getParentCount() > 0 ? rw.parseCommit(commit.getParent(0).getId()) : null;
            AbstractTreeIterator oldTree = parent == null ? new EmptyTreeIterator() : prepareTreeParser(repo, parent);
            AbstractTreeIterator newTree = prepareTreeParser(repo, commit);
            try (DiffFormatter df = new DiffFormatter(new ByteArrayOutputStream())) {
                df.setRepository(repo);
                return df.scan(oldTree, newTree).stream()
                        .map(e -> e.getChangeType() == DiffEntry.ChangeType.DELETE ? e.getOldPath() : e.getNewPath())
                        .toList();
            }
        }
    }

    private static AbstractTreeIterator prepareTreeParser(Repository repo, RevCommit commit) throws Exception {
        try (ObjectReader reader = repo.newObjectReader()) {
            CanonicalTreeParser treeParser = new CanonicalTreeParser();
            treeParser.reset(reader, commit.getTree().getId());
            return treeParser;
        }
    }

    private static String normalizePath(String raw) {
        if (raw == null) {
            return null;
        }
        String p = raw.trim().replace("\\", "/");
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        return p;
    }
}
