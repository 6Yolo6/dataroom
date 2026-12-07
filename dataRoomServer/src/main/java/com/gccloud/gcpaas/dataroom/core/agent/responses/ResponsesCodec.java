package com.gccloud.gcpaas.dataroom.core.agent.responses;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.*;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolChoice;
import io.agentscope.core.model.ToolSchema;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.*;

/** Stateless Responses wire format. Original output items carry encrypted reasoning between tool rounds. */
@Slf4j
final class ResponsesCodec {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String OUTPUT_METADATA = "dataroom.responses.output";
    private ResponsesCodec() {}

    static URI endpoint(String configured) {
        String base = configured == null || configured.isBlank() ? "https://api.openai.com/v1" : configured.trim();
        URI uri;
        try { uri = URI.create(base); } catch (IllegalArgumentException ex) {
            log.warn("Invalid Responses model URL ({})", ex.getClass().getSimpleName());
            throw failure("Invalid model base URL");
        }
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw failure("Model URL must be HTTP(S) without credentials, query or fragment");
        }
        String path = Optional.ofNullable(uri.getPath()).orElse("").replaceAll("/+$", "");
        if (!path.endsWith("/responses")) path += path.isEmpty() ? "/v1/responses" : "/responses";
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + path);
    }

    static Map<String, Object> request(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        if (options.getModelName() == null || options.getModelName().isBlank()) throw failure("Model name is required");
        if (options.getApiKey() == null || options.getApiKey().isBlank()) throw failure("Model API key is required");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", options.getModelName());
        request.put("input", input(messages));
        request.put("stream", Boolean.TRUE.equals(options.getStream()));
        request.put("store", false);
        request.put("include", List.of("reasoning.encrypted_content"));
        if (tools != null && !tools.isEmpty()) {
            request.put("tools", tools.stream().map(tool -> {
                Map<String, Object> spec = new LinkedHashMap<>();
                spec.put("type", "function"); spec.put("name", tool.getName()); spec.put("description", tool.getDescription());
                spec.put("parameters", tool.getParameters().isEmpty() ? Map.of("type", "object", "properties", Map.of()) : tool.getParameters());
                // MCP schemas have optional fields. Do not silently turn them into required fields.
                spec.put("strict", Boolean.TRUE.equals(tool.getStrict()));
                return spec;
            }).toList());
            ToolChoice choice = options.getToolChoice();
            if (choice instanceof ToolChoice.Specific specific) request.put("tool_choice", Map.of("type", "function", "name", specific.toolName()));
            else if (choice instanceof ToolChoice.None) request.put("tool_choice", "none");
            else if (choice instanceof ToolChoice.Required) request.put("tool_choice", "required");
            else request.put("tool_choice", "auto");
            if (options.getParallelToolCalls() != null) request.put("parallel_tool_calls", options.getParallelToolCalls());
        }
        if (options.getTemperature() != null) request.put("temperature", options.getTemperature());
        if (options.getTopP() != null) request.put("top_p", options.getTopP());
        Integer limit = options.getMaxCompletionTokens() != null ? options.getMaxCompletionTokens() : options.getMaxTokens();
        if (limit != null) request.put("max_output_tokens", limit);
        if (options.getReasoningEffort() != null && !options.getReasoningEffort().isBlank()) request.put("reasoning", Map.of("effort", options.getReasoningEffort()));
        if (options.getResponseFormat() != null) throw failure("Responses structured output uses the agent's function-tool fallback");
        return request;
    }

    static List<Map<String, Object>> input(List<Msg> messages) {
        List<Map<String, Object>> input = new ArrayList<>();
        for (Msg message : messages) {
            if (message.getRole() == MsgRole.ASSISTANT) {
                Object stored = message.getMetadata().get(OUTPUT_METADATA);
                List<?> original = stored instanceof List<?> list ? list : null;
                if (original != null) {
                    for (Object item : original) input.add(JSON.convertValue(item, new TypeReference<Map<String, Object>>() {}));
                    continue; // Full original output already includes text and function calls, in order.
                }
            }
            List<Map<String, Object>> content = new ArrayList<>();
            for (ContentBlock block : message.getContent()) {
                if (block instanceof ToolUseBlock call) {
                    flush(input, content, message.getRole());
                    if (call.hasMalformedArguments()) throw failure("Refusing to replay malformed function arguments");
                    input.add(Map.of("type", "function_call", "call_id", required(call.getId(), "call ID"),
                            "name", required(call.getName(), "tool name"), "arguments", stringify(call.getInput())));
                } else if (block instanceof ToolResultBlock result) {
                    flush(input, content, message.getRole());
                    input.add(Map.of("type", "function_call_output", "call_id", required(result.getId(), "result call ID"),
                            "output", toolOutput(result)));
                } else if (block instanceof ThinkingBlock) {
                    // Unverified reasoning from another protocol is not part of user-visible input.
                } else {
                    content.add(content(block, message.getRole() == MsgRole.ASSISTANT));
                }
            }
            flush(input, content, message.getRole());
        }
        return input;
    }

    private static void flush(List<Map<String, Object>> input, List<Map<String, Object>> content, MsgRole role) {
        if (content.isEmpty()) return;
        String wireRole = role == MsgRole.SYSTEM ? "system" : role == MsgRole.ASSISTANT ? "assistant" : "user";
        input.add(Map.of("role", wireRole, "content", new ArrayList<>(content))); content.clear();
    }

    private static Object toolOutput(ToolResultBlock result) {
        if (result.getOutput().stream().allMatch(TextBlock.class::isInstance)) {
            return String.join("\n", result.getOutput().stream().map(TextBlock.class::cast).map(TextBlock::getText).toList());
        }
        return result.getOutput().stream().map(block -> content(block, false)).toList();
    }

    private static Map<String, Object> content(ContentBlock block, boolean assistant) {
        if (block instanceof TextBlock text) return Map.of("type", assistant ? "output_text" : "input_text", "text", text.getText());
        Source source;
        if (block instanceof ImageBlock image) source = image.getSource();
        else if (block instanceof DataBlock data) source = data.getSource();
        else throw failure("Unsupported Responses media block: " + block.getClass().getSimpleName());
        if (assistant) throw failure("Assistant image history is not supported");
        String url;
        if (source instanceof URLSource link) {
            String mime = link.getMimeType();
            if (block instanceof DataBlock && (mime == null || !mime.startsWith("image/"))) throw failure("Only image data blocks are supported");
            url = link.getUrl();
            if (url == null || !(url.startsWith("https://") || url.startsWith("http://") || url.startsWith("data:image/"))) throw failure("Unsupported image URL scheme");
        } else if (source instanceof Base64Source base64) {
            if (base64.getMediaType() == null || !base64.getMediaType().startsWith("image/")) throw failure("Only image base64 blocks are supported");
            url = "data:" + base64.getMediaType() + ";base64," + base64.getData();
        } else throw failure("Unsupported image source");
        return Map.of("type", "input_image", "image_url", url);
    }

    static String stringify(Object value) {
        try { return JSON.writeValueAsString(value); } catch (Exception ex) {
            log.warn("Cannot serialize Responses request ({})", ex.getClass().getSimpleName());
            throw failure("Cannot serialize Responses request");
        }
    }
    static JsonNode parse(String value) {
        try { return JSON.readTree(value); } catch (Exception ex) {
            log.warn("Invalid Responses JSON ({})", ex.getClass().getSimpleName());
            throw failure("Invalid Responses JSON");
        }
    }
    static String required(String value, String description) {
        if (value == null || value.isBlank()) throw failure("Missing " + description); return value;
    }
    static ProtocolException failure(String message) { return new ProtocolException(message); }
    static final class ProtocolException extends RuntimeException {
        ProtocolException(String message) { super(message); }
    }
}
