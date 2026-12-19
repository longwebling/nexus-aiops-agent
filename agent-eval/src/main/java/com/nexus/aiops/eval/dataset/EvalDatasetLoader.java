package com.nexus.aiops.eval.dataset;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.EvalCaseCategory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/**
 * Loads the 40-case stratified offline evaluation dataset from classpath resources:
 * - 01-single-cause.json (16 cases)
 * - 02-compound-cause.json (10 cases)
 * - 03-noise-interference.json (8 cases)
 * - 04-gateway-fault.json (6 cases)
 */
@Component
public class EvalDatasetLoader {

    private static final List<String> DATASET_FILES = List.of(
            "datasets/01-single-cause.json",
            "datasets/02-compound-cause.json",
            "datasets/03-noise-interference.json",
            "datasets/04-gateway-fault.json"
    );

    private final ObjectMapper objectMapper;

    public EvalDatasetLoader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<EvalCase> loadAll() {
        List<EvalCase> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (String path : DATASET_FILES) {
            ClassPathResource res = new ClassPathResource(path);
            try (InputStream is = res.getInputStream()) {
                List<EvalCase> part = objectMapper.readValue(is, new TypeReference<>() {});
                for (EvalCase c : part) {
                    if (!seenIds.add(c.caseId())) {
                        throw new IllegalStateException("Duplicate eval caseId detected: " + c.caseId());
                    }
                    all.add(c);
                }
            } catch (IOException e) {
                throw new IllegalStateException("Failed to load eval dataset resource: " + path, e);
            }
        }
        return List.copyOf(all);
    }

    /**
     * Selects up to `limit` cases using deterministic round-robin stratified sampling
     * across all 4 EvalCaseCategory buckets so small smoke batches remain balanced.
     */
    public List<EvalCase> loadStratified(int limit) {
        List<EvalCase> all = loadAll();
        if (limit <= 0 || limit >= all.size()) {
            return all;
        }
        Map<EvalCaseCategory, Deque<EvalCase>> buckets = new LinkedHashMap<>();
        for (EvalCaseCategory cat : EvalCaseCategory.values()) {
            buckets.put(cat, new ArrayDeque<>());
        }
        for (EvalCase c : all) {
            buckets.get(c.caseCategory()).addLast(c);
        }

        List<EvalCase> selected = new ArrayList<>(limit);
        while (selected.size() < limit) {
            boolean progressed = false;
            for (EvalCaseCategory cat : EvalCaseCategory.values()) {
                Deque<EvalCase> q = buckets.get(cat);
                if (!q.isEmpty() && selected.size() < limit) {
                    selected.add(q.pollFirst());
                    progressed = true;
                }
            }
            if (!progressed) {
                break;
            }
        }
        return List.copyOf(selected);
    }
}
