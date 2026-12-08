package com.gccloud.gcpaas.dataroom.core.agent.responses;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.*;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpResponse;
import io.agentscope.core.model.transport.HttpTransport;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.*;

import static com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesCodec.*;

/** Native /responses adapter for AgentScope. Requests are stateless and never automatically retried. */
public final class ResponsesModel extends ChatModelBase {
    private final GenerateOptions defaults;
    private final HttpTransport transport;
    private final Duration timeout;

    public ResponsesModel(String apiKey, String modelName, String baseUrl, boolean stream,
                          String reasoningEffort, int timeoutSeconds) {
        this(apiKey, modelName, baseUrl, stream, reasoningEffort, timeoutSeconds, ResponsesTransports.forTimeout(timeoutSeconds));
    }

    ResponsesModel(String apiKey, String modelName, String baseUrl, boolean stream,
                   String reasoningEffort, int timeoutSeconds, HttpTransport transport) {
        if (timeoutSeconds < 1 || timeoutSeconds > 1800) throw new IllegalArgumentException("Responses timeout must be 1..1800 seconds");
        this.defaults = GenerateOptions.builder().apiKey(apiKey).modelName(modelName).baseUrl(baseUrl)
                .stream(stream).reasoningEffort(reasoningEffort).build();
        this.transport = Objects.requireNonNull(transport);
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        setSupportsToolChoiceSpecific(true);
        endpoint(baseUrl); // Validate configuration without making a model request.
    }

    @Override public String getModelName() { return defaults.getModelName(); }

    @Override protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.defer(() -> {
            GenerateOptions effective = GenerateOptions.mergeOptions(options, defaults);
            Map<String, Object> body = request(messages, tools, effective);
            ResponsesDiagnostics diagnostics = new ResponsesDiagnostics(effective.getApiKey(),
                    Boolean.TRUE.equals(effective.getStream()), Math.toIntExact(timeout.toSeconds()));
            diagnostics.started(effective.getModelName(), messages.size(), tools == null ? 0 : tools.size());
            HttpRequest wire = HttpRequest.builder().url(endpoint(effective.getBaseUrl()).toString()).method("POST")
                    .header("Content-Type", "application/json")
                    .header("Accept", Boolean.TRUE.equals(effective.getStream()) ? "text/event-stream" : "application/json")
                    .header("Authorization", "Bearer " + effective.getApiKey())
                    .header("X-Client-Request-Id", diagnostics.traceId).body(stringify(body)).build();
            ResponseState state = new ResponseState(diagnostics);
            if (Boolean.TRUE.equals(effective.getStream())) {
                return transport.stream(wire).doOnNext(ignored -> diagnostics.receivedEvent()).timeout(timeout)
                        .map(state::accept).takeUntil(ignored -> state.completed)
                        .concatMapIterable(chunks -> chunks)
                        .concatWith(Flux.defer(() -> state.completed ? Flux.empty() : Flux.error(failure("Responses stream ended before response.completed"))))
                        .onErrorMap(diagnostics::transport);
            }
            return Flux.defer(() -> {
                HttpResponse response = transport.execute(wire);
                if (!response.isSuccessful()) throw diagnostics.http(response.getStatusCode(), response.getBody(),
                        response.getHeaders().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("x-request-id"))
                                .map(Map.Entry::getValue).findFirst().orElse(""));
                return Flux.fromIterable(state.finish(parse(response.getBody())));
            }).subscribeOn(Schedulers.boundedElastic()).timeout(timeout).onErrorMap(diagnostics::transport);
        }).onErrorMap(error -> error instanceof ProtocolException ? error
                : failure("Responses transport failed (" + error.getClass().getSimpleName() + "); check endpoint, API key and connectivity"));
    }

    /** All mutable state belongs to one subscription; no session/history shared between users. */
    private static final class ResponseState {
        private final long started = System.nanoTime();
        private final String localId = UUID.randomUUID().toString();
        private final StringBuilder streamedText = new StringBuilder();
        private final TreeMap<Integer, JsonNode> items = new TreeMap<>();
        private boolean completed;
        private String responseId;
        private final ResponsesDiagnostics diagnostics;

        ResponseState(ResponsesDiagnostics diagnostics) { this.diagnostics = diagnostics; }

        List<ChatResponse> accept(String data) {
            JsonNode event = parse(data);
            String type = event.path("type").asText();
            if (type.equals("error") || type.equals("response.failed") || type.equals("response.incomplete")) {
                throw diagnostics.event(type, event, responseId);
            }
            if (type.equals("response.created") || type.equals("response.in_progress")) {
                responseId = event.path("response").path("id").asText(localId);
            } else if (type.equals("response.output_text.delta")) {
                String delta = event.path("delta").asText(); streamedText.append(delta);
                return delta.isEmpty() ? List.of() : List.of(chunk(List.of(TextBlock.builder().text(delta).build()), null, null));
            } else if (type.equals("response.output_item.added") || type.equals("response.output_item.done")) {
                if (!event.path("item").isObject() || !event.has("output_index")) throw failure("Malformed Responses output item event");
                items.put(event.path("output_index").asInt(), event.path("item").deepCopy());
            } else if (type.equals("response.function_call_arguments.delta")) {
                JsonNode item = items.get(event.path("output_index").asInt(-1));
                if (item != null && item.isObject()) ((com.fasterxml.jackson.databind.node.ObjectNode) item)
                        .put("arguments", item.path("arguments").asText() + event.path("delta").asText());
            } else if (type.equals("response.function_call_arguments.done")) {
                JsonNode item = items.get(event.path("output_index").asInt(-1));
                if (item != null && item.isObject()) ((com.fasterxml.jackson.databind.node.ObjectNode) item)
                        .put("arguments", event.path("arguments").asText());
            } else if (type.equals("response.completed")) {
                return finish(event.path("response"));
            }
            return List.of();
        }

        List<ChatResponse> finish(JsonNode response) {
            if (completed) throw failure("Duplicate Responses terminal event");
            String status = response.path("status").asText();
            if (!"completed".equals(status)) throw diagnostics.event("response." + (status.isBlank() ? "invalid_status" : status), response, responseId);
            responseId = response.path("id").asText(responseId == null ? localId : responseId);
            JsonNode output = response.get("output");
            if (output == null && !items.isEmpty()) output = JSON.valueToTree(items.values());
            if (output == null || !output.isArray()) throw failure("Responses output array is missing");
            List<Map<String, Object>> original = JSON.convertValue(output, new TypeReference<>() {});
            StringBuilder text = new StringBuilder();
            List<ContentBlock> blocks = new ArrayList<>();
            Set<String> callIds = new HashSet<>();
            for (JsonNode item : output) {
                switch (item.path("type").asText()) {
                    case "message" -> {
                        for (JsonNode part : item.path("content")) {
                            if (part.path("type").asText().equals("output_text")) text.append(part.path("text").asText());
                            else if (part.path("type").asText().equals("refusal")) text.append(part.path("refusal").asText());
                            else throw failure("Unsupported Responses output content");
                        }
                    }
                    case "function_call" -> {
                        String callId = required(item.path("call_id").asText(), "Responses call_id");
                        if (!callIds.add(callId)) throw failure("Duplicate Responses call_id");
                        String name = required(item.path("name").asText(), "Responses function name");
                        JsonNode args = parse(required(item.path("arguments").asText(), "Responses function arguments"));
                        if (!args.isObject()) throw failure("Responses function arguments must be a JSON object");
                        Map<String, Object> input = JSON.convertValue(args, new TypeReference<>() {});
                        blocks.add(ToolUseBlock.builder().id(callId).name(name).input(input).build());
                    }
                    case "reasoning" -> { /* Preserved opaquely in metadata, never exposed as text. */ }
                    default -> throw failure("Unsupported Responses output item type");
                }
            }
            if (!text.toString().startsWith(streamedText.toString())) throw failure("Responses final text differs from streamed prefix");
            String remaining = text.substring(streamedText.length());
            if (!remaining.isEmpty()) blocks.add(0, TextBlock.builder().text(remaining).build());
            if (text.isEmpty() && blocks.isEmpty()) throw failure("Responses contained no message or function calls");
            JsonNode usage = response.path("usage");
            ChatUsage tokens = new ChatUsage(usage.path("input_tokens").asInt(), usage.path("output_tokens").asInt(),
                    usage.path("input_tokens_details").path("cached_tokens").asInt(), 0,
                    usage.path("output_tokens_details").path("reasoning_tokens").asInt(), 0,
                    (System.nanoTime() - started) / 1_000_000_000.0);
            boolean hasTools = blocks.stream().anyMatch(ToolUseBlock.class::isInstance);
            completed = true;
            diagnostics.completed(response);
            return List.of(chunk(blocks, tokens, hasTools ? "tool_calls" : "stop", Map.of(OUTPUT_METADATA, original)));
        }

        private ChatResponse chunk(List<ContentBlock> blocks, ChatUsage usage, String reason) {
            return chunk(blocks, usage, reason, null);
        }
        private ChatResponse chunk(List<ContentBlock> blocks, ChatUsage usage, String reason, Map<String, Object> metadata) {
            return ChatResponse.builder().id(localId).content(blocks)
                    .usage(usage).metadata(metadata).finishReason(reason).build();
        }
    }
}
