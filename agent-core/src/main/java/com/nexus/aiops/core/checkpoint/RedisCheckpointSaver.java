package com.nexus.aiops.core.checkpoint;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Redis-backed BaseCheckpointSaver using Spring StringRedisTemplate + Jackson ObjectMapper.
 * Persists full graph checkpoints under nexus:graph:ckpt:{threadId} with 24h TTL and
 * hydrates all StateModels domain records so OverAllState.value(key, Class) works across restarts.
 */
@Component
public class RedisCheckpointSaver implements BaseCheckpointSaver {

    private static final Logger log = LoggerFactory.getLogger(RedisCheckpointSaver.class);
    public static final String KEY_PREFIX = "nexus:graph:ckpt:";
    public static final String GRAPH_VERSION = "1.0";
    public static final long DEFAULT_TTL_SECONDS = 86400L;

    public record StoredCheckpoint(
            String id,
            String nodeId,
            String nextNodeId,
            Map<String, Object> state
    ) {
    }

    public record CheckpointEnvelope(
            String graphVersion,
            String threadId,
            String interruptedBeforeNode,
            List<StoredCheckpoint> checkpoints,
            Instant savedAt
    ) {
    }

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final long ttlSeconds;

    @Autowired
    public RedisCheckpointSaver(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${nexus.checkpoint.ttl-seconds:86400}") long ttlSeconds
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper.copy()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.ttlSeconds = ttlSeconds > 0 ? ttlSeconds : DEFAULT_TTL_SECONDS;
    }

    public RedisCheckpointSaver(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, DEFAULT_TTL_SECONDS);
    }

    @Override
    public Collection<Checkpoint> list(RunnableConfig config) {
        String threadId = resolveThreadId(config);
        Optional<CheckpointEnvelope> envelopeOpt = loadEnvelope(threadId);
        if (envelopeOpt.isEmpty() || envelopeOpt.get().checkpoints() == null) {
            return List.of();
        }
        List<Checkpoint> result = new ArrayList<>();
        for (StoredCheckpoint stored : envelopeOpt.get().checkpoints()) {
            result.add(toHydratedCheckpoint(stored));
        }
        return Collections.unmodifiableCollection(result);
    }

    @Override
    public Optional<Checkpoint> get(RunnableConfig config) {
        String threadId = resolveThreadId(config);
        Optional<CheckpointEnvelope> envelopeOpt = loadEnvelope(threadId);
        if (envelopeOpt.isEmpty() || envelopeOpt.get().checkpoints() == null || envelopeOpt.get().checkpoints().isEmpty()) {
            return Optional.empty();
        }
        List<StoredCheckpoint> storedList = envelopeOpt.get().checkpoints();
        Optional<String> requestedId = config == null ? Optional.empty() : config.checkPointId();
        if (requestedId.isPresent()) {
            String targetId = requestedId.get();
            return storedList.stream()
                    .filter(c -> targetId.equals(c.id()))
                    .findFirst()
                    .map(this::toHydratedCheckpoint);
        }
        LinkedList<Checkpoint> hydrated = new LinkedList<>();
        for (StoredCheckpoint s : storedList) {
            hydrated.add(toHydratedCheckpoint(s));
        }
        return getLast(hydrated, config);
    }

    @Override
    public RunnableConfig put(RunnableConfig config, Checkpoint checkpoint) throws Exception {
        String threadId = resolveThreadId(config);
        LinkedList<StoredCheckpoint> list = loadEnvelope(threadId)
                .map(env -> env.checkpoints() == null
                        ? new LinkedList<StoredCheckpoint>()
                        : new LinkedList<>(env.checkpoints()))
                .orElseGet(LinkedList::new);

        StoredCheckpoint stored = new StoredCheckpoint(
                checkpoint.getId(),
                checkpoint.getNodeId(),
                checkpoint.getNextNodeId(),
                checkpoint.getState() == null ? Map.of() : new LinkedHashMap<>(checkpoint.getState())
        );

        Optional<String> existingId = config == null ? Optional.empty() : config.checkPointId();
        if (existingId.isPresent()) {
            String targetId = existingId.get();
            int matchIndex = -1;
            for (int i = 0; i < list.size(); i++) {
                if (targetId.equals(list.get(i).id())) {
                    matchIndex = i;
                    break;
                }
            }
            if (matchIndex >= 0) {
                list.set(matchIndex, stored);
            } else {
                list.push(stored);
            }
        } else {
            list.push(stored);
        }

        String interruptedBefore = list.peek() != null ? list.peek().nextNodeId() : checkpoint.getNextNodeId();
        CheckpointEnvelope envelope = new CheckpointEnvelope(
                GRAPH_VERSION,
                threadId,
                interruptedBefore,
                List.copyOf(list),
                Instant.now()
        );
        saveEnvelope(threadId, envelope);

        RunnableConfig.Builder builder = config != null ? RunnableConfig.builder(config) : RunnableConfig.builder();
        return builder.threadId(threadId).checkPointId(checkpoint.getId()).build();
    }

    @Override
    public boolean clear(RunnableConfig config) {
        String threadId = resolveThreadId(config);
        return Boolean.TRUE.equals(redisTemplate.delete(keyFor(threadId)));
    }

    public boolean exists(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return false;
        }
        return loadEnvelope(threadId)
                .map(env -> env.checkpoints() != null && !env.checkpoints().isEmpty())
                .orElse(false);
    }

    public Optional<CheckpointEnvelope> loadEnvelope(String threadId) {
        String raw = redisTemplate.opsForValue().get(keyFor(threadId));
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(raw, CheckpointEnvelope.class));
        } catch (Exception e) {
            log.error("Failed to deserialize checkpoint envelope for threadId={}: {}", threadId, e.getMessage(), e);
            return Optional.empty();
        }
    }

    private void saveEnvelope(String threadId, CheckpointEnvelope envelope) throws JsonProcessingException {
        String json = objectMapper.writeValueAsString(envelope);
        redisTemplate.opsForValue().set(keyFor(threadId), json, Duration.ofSeconds(ttlSeconds));
    }

    private Checkpoint toHydratedCheckpoint(StoredCheckpoint stored) {
        Map<String, Object> hydratedState = hydrateState(stored.state());
        return Checkpoint.builder()
                .id(stored.id())
                .nodeId(stored.nodeId())
                .nextNodeId(stored.nextNodeId())
                .state(hydratedState)
                .build();
    }

    /**
     * Converts deserialized JSON Maps/Lists back into exact StateModels records, enums,
     * Sets, and Integers so OverAllState.value(key, Type.class) never throws ClassCastException.
     */
    public Map<String, Object> hydrateState(Map<String, Object> rawState) {
        Map<String, Object> hydrated = new LinkedHashMap<>();
        if (rawState == null || rawState.isEmpty()) {
            return hydrated;
        }
        for (Map.Entry<String, Object> entry : rawState.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (val == null) {
                continue;
            }
            hydrated.put(key, hydrateValue(key, val));
        }
        return hydrated;
    }

    private Object hydrateValue(String key, Object val) {
        return switch (key) {
            case GraphStateKeys.THREAD_ID, GraphStateKeys.TARGET_SERVICE, GraphStateKeys.RAW_QUERY ->
                    val instanceof String s ? s : String.valueOf(val);
            case GraphStateKeys.TRIGGER_SOURCE ->
                    val instanceof TriggerSource ts ? ts : objectMapper.convertValue(val, TriggerSource.class);
            case GraphStateKeys.ALERT_PAYLOAD ->
                    objectMapper.convertValue(val, new TypeReference<LinkedHashMap<String, Object>>() {});
            case GraphStateKeys.TIME_WINDOW ->
                    val instanceof IncidentTimeWindow w ? w : objectMapper.convertValue(val, IncidentTimeWindow.class);
            case GraphStateKeys.TRIAGE_DECISION ->
                    val instanceof TriageDecision t ? t : objectMapper.convertValue(val, TriageDecision.class);
            case GraphStateKeys.LOG_EVIDENCES,
                 GraphStateKeys.SQL_EVIDENCES,
                 GraphStateKeys.GIT_EVIDENCES,
                 GraphStateKeys.METRICS_EVIDENCES -> {
                if (val instanceof DiagnosticEvidence ev) {
                    yield ev;
                }
                if (val instanceof Collection<?>) {
                    yield objectMapper.convertValue(val, new TypeReference<List<DiagnosticEvidence>>() {});
                }
                yield objectMapper.convertValue(val, DiagnosticEvidence.class);
            }
            case GraphStateKeys.LOG_RUN_STATS,
                 GraphStateKeys.SQL_RUN_STATS,
                 GraphStateKeys.GIT_RUN_STATS,
                 GraphStateKeys.METRICS_RUN_STATS ->
                    val instanceof BranchRunStats stats ? stats : objectMapper.convertValue(val, BranchRunStats.class);
            case GraphStateKeys.MERGED_EVIDENCE_BUNDLE ->
                    val instanceof EvidenceBundle b ? b : objectMapper.convertValue(val, EvidenceBundle.class);
            case GraphStateKeys.GLOBAL_STEP_COUNT, GraphStateKeys.TOTAL_TOKENS_USED ->
                    val instanceof Number n ? n.intValue() : objectMapper.convertValue(val, Integer.class);
            case GraphStateKeys.CALLED_TOOL_FINGERPRINTS ->
                    objectMapper.convertValue(val, new TypeReference<LinkedHashSet<String>>() {});
            case GraphStateKeys.ROOT_CAUSE_REPORT ->
                    val instanceof RootCauseReport r ? r : objectMapper.convertValue(val, RootCauseReport.class);
            case GraphStateKeys.APPROVAL_TICKET ->
                    val instanceof ApprovalTicket t ? t : objectMapper.convertValue(val, ApprovalTicket.class);
            case GraphStateKeys.OPS_EXECUTION_RESULT ->
                    val instanceof OpsExecutionResult r ? r : objectMapper.convertValue(val, OpsExecutionResult.class);
            case GraphStateKeys.VERIFICATION_RESULT ->
                    val instanceof VerificationResult r ? r : objectMapper.convertValue(val, VerificationResult.class);
            default -> val;
        };
    }

    private static String resolveThreadId(RunnableConfig config) {
        if (config == null) {
            return "default";
        }
        return config.threadId().orElse("default");
    }

    public static String keyFor(String threadId) {
        return KEY_PREFIX + threadId;
    }
}
