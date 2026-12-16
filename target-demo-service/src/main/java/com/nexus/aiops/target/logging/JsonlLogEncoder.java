package com.nexus.aiops.target.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight Logback encoder outputting strict single-line JSONL records
 * consumed directly by mcp-log-server.
 */
public class JsonlLogEncoder extends EncoderBase<ILoggingEvent> {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private String serviceName = "target-demo-service";

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    @Override
    public byte[] headerBytes() {
        return new byte[0];
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
        record.put("level", event.getLevel().toString());
        record.put("service", serviceName);

        Map<String, String> mdc = event.getMDCPropertyMap();
        record.put("traceId", mdc != null ? mdc.getOrDefault("traceId", "") : "");
        record.put("endpoint", mdc != null ? mdc.getOrDefault("endpoint", "") : "");
        record.put("thread", event.getThreadName());
        record.put("logger", event.getLoggerName());
        record.put("message", event.getFormattedMessage());

        IThrowableProxy throwable = event.getThrowableProxy();
        if (throwable != null) {
            record.put("exceptionClass", throwable.getClassName());
            record.put("stackTrace", ThrowableProxyUtil.asString(throwable));
        } else {
            record.put("exceptionClass", null);
            record.put("stackTrace", null);
        }

        try {
            String line = OBJECT_MAPPER.writeValueAsString(record) + "\n";
            return line.getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            String fallback = "{\"timestamp\":\"" + Instant.now() + "\",\"level\":\"ERROR\",\"message\":\"Failed to encode log\"}\n";
            return fallback.getBytes(StandardCharsets.UTF_8);
        }
    }

    @Override
    public byte[] footerBytes() {
        return new byte[0];
    }
}
