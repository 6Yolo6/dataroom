package com.gccloud.gcpaas.dataroom.core.agent.responses;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.core.model.transport.HttpTransportException;
import lombok.extern.slf4j.Slf4j;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import static com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesCodec.*;

/** Per-request, bounded diagnostics. Never logs request bodies, raw response bodies or credentials. */
@Slf4j
final class ResponsesDiagnostics {
    final String traceId = "drsp_" + UUID.randomUUID().toString().replace("-", "");
    private final String apiKey;
    private final boolean streaming;
    private final int timeoutSeconds;
    private final long started = System.nanoTime();
    private volatile boolean receivedEvent;

    ResponsesDiagnostics(String apiKey, boolean streaming, int timeoutSeconds) {
        this.apiKey = apiKey;
        this.streaming = streaming;
        this.timeoutSeconds = timeoutSeconds;
    }

    void started(String model, int messages, int tools) {
        log.info("Responses request trace_id={} model={} messages={} tools={} stream={} timeout_seconds={}",
                traceId, field(model), messages, tools, streaming, timeoutSeconds);
    }

    void receivedEvent() { receivedEvent = true; }

    void completed(JsonNode response) {
        log.info("Responses completed trace_id={} response_id={} elapsed_ms={}", traceId,
                field(response.path("id").asText()), elapsed());
    }

    ProtocolException event(String type, JsonNode event, String previousResponseId) {
        JsonNode response = event.path("response").isObject() ? event.path("response") : event;
        JsonNode error = response.path("error").isObject() ? response.path("error")
                : event.path("error").isObject() ? event.path("error") : event;
        String responseId = response.path("id").asText(previousResponseId);
        String requestId = first(event.path("request_id").asText(), response.path("request_id").asText(), error.path("request_id").asText());
        return report(type, null, error, response.path("incomplete_details").path("reason").asText(), responseId, requestId);
    }

    ProtocolException http(int status, String body, String requestId) {
        JsonNode root = JSON.createObjectNode();
        if (body != null && body.length() <= 65536) {
            try { root = JSON.readTree(body); } catch (Exception ignored) { log.debug("Non-JSON Responses HTTP error body ({})", ignored.getClass().getSimpleName()); }
        }
        if (root == null) root = JSON.createObjectNode();
        JsonNode error = root.path("error").isObject() ? root.path("error") : JSON.createObjectNode();
        return report("http_error", status, error, "", root.path("id").asText(),
                first(requestId, root.path("request_id").asText(), error.path("request_id").asText()));
    }

    Throwable transport(Throwable error) {
        if (error instanceof ProtocolException) return error;
        // Inspect typed metadata only. getMessage()/toString() may embed credentials and the raw body.
        Throwable current = error;
        String timeoutCode = null;
        for (int i = 0; current != null && i < 8; i++, current = current.getCause()) {
            if (current instanceof HttpTransportException http && http.getStatusCode() != null)
                return http(http.getStatusCode(), http.getResponseBody(), "");
            if (current instanceof TimeoutException || current instanceof HttpTimeoutException || current instanceof SocketTimeoutException)
                timeoutCode = current.getClass().getSimpleName();
        }
        boolean timedOut = timeoutCode != null;
        String phase = streaming ? (receivedEvent ? "stream_idle" : "first_event") : "request";
        String message = timedOut
                ? (streaming ? (receivedEvent ? "等待下一个 SSE 数据事件超时" : "等待首个 SSE 数据事件超时") : "等待完整模型响应超时")
                    + "（配置 " + timeoutSeconds + " 秒）。可在模型源配置的高级设置中调整；已有任务保留原配置，请新建任务后重试。"
                : "Check endpoint, API key and connectivity. Request/idle timeout is " + timeoutSeconds + " seconds.";
        return report("transport_error", null, JSON.createObjectNode()
                .put("code", timedOut ? timeoutCode : error.getClass().getSimpleName())
                .put("phase", timedOut ? phase : "")
                .put("message", message), "", "", "");
    }

    private ProtocolException report(String event, Integer status, JsonNode error, String reason, String responseId, String requestId) {
        StringBuilder summary = new StringBuilder("Responses ").append(field(event))
                .append(" [trace_id=").append(traceId);
        if (status != null) summary.append(" http_status=").append(status);
        append(summary, "code", error.path("code").asText());
        append(summary, "error_type", error.path("type").asText());
        append(summary, "param", error.path("param").asText());
        append(summary, "reason", reason);
        append(summary, "response_id", responseId);
        append(summary, "request_id", requestId);
        append(summary, "phase", error.path("phase").asText());
        summary.append(" timeout_seconds=").append(timeoutSeconds);
        summary.append(" elapsed_ms=").append(elapsed()).append("] ");
        String message = error.path("message").asText();
        summary.append(message == null || message.isBlank() ? "Upstream supplied no error message." : sanitize(message));
        summary.append("; no function calls from this response will execute");
        log.warn("{}", summary);
        return failure(summary.toString());
    }

    private void append(StringBuilder summary, String name, String value) {
        if (value != null && !value.isBlank()) summary.append(' ').append(name).append('=').append(field(value));
    }

    private String field(String value) {
        if (value == null || value.isBlank()) return "unknown";
        if (apiKey != null && !apiKey.isEmpty() && value.contains(apiKey)) return "[redacted]";
        return value.length() <= 160 && value.matches("[A-Za-z0-9_.:/\\[\\]-]+") ? value : "[redacted]";
    }

    private String sanitize(String message) {
        String clean = message;
        if (apiKey != null && !apiKey.isEmpty()) clean = clean.replace(apiKey, "[redacted]");
        if (clean.length() > 8192) clean = clean.substring(0, 8192);
        clean = clean.replaceAll("(?is)```.*?```", "[payload redacted]")
                .replaceAll("(?s)\\{.*\\}", "[payload redacted]")
                .replaceAll("(?i)https?://[^\\s<>]+", "[url redacted]")
                .replaceAll("(?i)Bearer\\s+[^\\s,;\\\"'}]+", "Bearer [redacted]")
                .replaceAll("(?i)\\b(api[-_ ]?key|authorization|password|passwd|access[_-]?token|refresh[_-]?token|secret)\\b\\s*[:=]\\s*(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;]+)", "$1=[redacted]")
                .replaceAll("\\b(?:sk|sess|ek)-[A-Za-z0-9_.-]+", "[redacted]")
                .replaceAll("\\b[A-Za-z0-9_+/=-]{48,}\\b", "[long value redacted]")
                .replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
        return clean.length() > 600 ? clean.substring(0, 600) + " [truncated]" : clean;
    }

    private long elapsed() { return (System.nanoTime() - started) / 1_000_000; }
    private static String first(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }
}
