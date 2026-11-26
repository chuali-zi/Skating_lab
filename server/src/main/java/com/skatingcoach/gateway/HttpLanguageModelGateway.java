package com.skatingcoach.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.gateway.AgentChatModels.AgentTurnReply;
import com.skatingcoach.gateway.AgentChatModels.ChatMessage;
import com.skatingcoach.gateway.AgentChatModels.ToolCall;
import com.skatingcoach.gateway.AgentChatModels.ToolSpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Server-side adapter for providers exposing the chat-completions HTTP wire format (including tool calling). */
@Component
public class HttpLanguageModelGateway implements LanguageModelGateway {
    private static final Logger log = LoggerFactory.getLogger(HttpLanguageModelGateway.class);
    private static final Set<Integer> TRANSIENT_STATUS = Set.of(408, 429, 500, 502, 503, 504);

    private final ObjectMapper mapper;
    private final HttpClient client;
    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final boolean jsonMode;
    private final int maxOutputTokens;

    public HttpLanguageModelGateway(ObjectMapper mapper,
            @Value("${skating.llm.endpoint:}") String endpoint,
            @Value("${skating.llm.api-key:}") String apiKey,
            @Value("${skating.llm.model:}") String model,
            @Value("${skating.llm.timeout-seconds:90}") long timeoutSeconds,
            @Value("${skating.llm.json-mode:false}") boolean jsonMode,
            @Value("${skating.llm.max-output-tokens:0}") int maxOutputTokens) {
        this.mapper = mapper;
        this.endpoint = endpoint.strip();
        this.apiKey = apiKey.strip();
        this.model = model.strip();
        this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        this.jsonMode = jsonMode;
        this.maxOutputTokens = maxOutputTokens;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        if (!this.endpoint.isEmpty()) {
            URI uri = URI.create(this.endpoint);
            if (!"https".equalsIgnoreCase(uri.getScheme()) &&
                    !("http".equalsIgnoreCase(uri.getScheme()) &&
                            List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()))) {
                throw new IllegalArgumentException("LLM endpoint must use HTTPS or loopback HTTP");
            }
            if (uri.getUserInfo() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("LLM endpoint must not contain user info or fragments");
            }
        }
    }

    @Override
    public boolean available() {
        return !endpoint.isEmpty() && !apiKey.isEmpty() && !model.isEmpty();
    }

    @Override
    public boolean supportsToolLoop() {
        return available();
    }

    @Override
    public ModelReply generate(String systemInstruction, String userInput) {
        AgentTurnReply turn = chat(List.of(
                ChatMessage.system(systemInstruction),
                ChatMessage.user(userInput)
        ), List.of(), jsonMode);
        if (turn.content() == null || turn.content().isBlank()) {
            throw new ModelGatewayException("INVALID_PROVIDER_RESPONSE", "云端模型没有返回可用内容。");
        }
        return new ModelReply(turn.content(), turn.model(), turn.inputTokens(), turn.outputTokens());
    }

    @Override
    public AgentTurnReply chat(List<ChatMessage> messages, List<ToolSpec> tools, boolean preferJsonObject) {
        if (!available()) {
            throw new ModelGatewayException("PROVIDER_UNAVAILABLE", "尚未配置云端模型。");
        }
        long startedNs = System.nanoTime();
        boolean hasTools = tools != null && !tools.isEmpty();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", model);
            payload.put("messages", serializeMessages(messages));
            if (hasTools) {
                List<Map<String, Object>> wireTools = new ArrayList<>(tools.size());
                for (ToolSpec tool : tools) {
                    Map<String, Object> fn = new LinkedHashMap<>();
                    fn.put("name", tool.name());
                    fn.put("description", tool.description());
                    fn.put("parameters", tool.parameters());
                    wireTools.add(Map.of("type", "function", "function", fn));
                }
                payload.put("tools", wireTools);
                payload.put("tool_choice", "auto");
            } else if (preferJsonObject && jsonMode) {
                payload.put("response_format", Map.of("type", "json_object"));
            }
            String lowerEndpoint = endpoint.toLowerCase(java.util.Locale.ROOT);
            if (lowerEndpoint.contains("api.openai.com")) {
                payload.put("reasoning_effort", "none");
                if (maxOutputTokens > 0) {
                    payload.put("max_completion_tokens", maxOutputTokens);
                }
            } else {
                if (maxOutputTokens > 0) {
                    payload.put("max_tokens", maxOutputTokens);
                }
                if (lowerEndpoint.contains("bigmodel.cn")) {
                    payload.put("thinking", Map.of("type", "disabled"));
                }
            }
            String body = mapper.writeValueAsString(payload);
            HttpResponse<String> response = sendWithTransientRetry(body);
            long durationMs = (System.nanoTime() - startedNs) / 1_000_000L;
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("LLM HTTP error status={} model={} durationMs={}", response.statusCode(), model, durationMs);
                throw new ModelGatewayException("PROVIDER_ERROR", "云端模型暂时无法处理请求（HTTP " + response.statusCode() + "）。");
            }
            JsonNode parsed = mapper.readTree(response.body());
            JsonNode choice = parsed.path("choices").path(0);
            String finishReason = choice.path("finish_reason").asText("");
            if ("length".equals(finishReason)) {
                throw new ModelGatewayException("PROVIDER_OUTPUT_TRUNCATED", "云端输出达到长度上限，未发布不完整结果。请调整服务端输出配置后重试。");
            }
            JsonNode messageNode = choice.path("message");
            List<ToolCall> toolCalls = parseToolCalls(messageNode.path("tool_calls"));
            JsonNode contentNode = messageNode.path("content");
            String content = contentNode.isTextual() ? contentNode.asText() : "";
            if (toolCalls.isEmpty() && content.isBlank()) {
                throw new ModelGatewayException("INVALID_PROVIDER_RESPONSE", "云端模型没有返回可用内容。");
            }
            JsonNode usage = parsed.path("usage");
            long promptTokens = usage.path("prompt_tokens").asLong(0);
            long completionTokens = usage.path("completion_tokens").asLong(0);
            long reasoningTokens = usage.path("completion_tokens_details").path("reasoning_tokens").asLong(0);
            String resolvedModel = parsed.path("model").asText(model);
            log.info("LLM turn completed model={} finish={} tools={} promptTokens={} completionTokens={} reasoningTokens={} durationMs={}",
                    resolvedModel, finishReason, toolCalls.size(), promptTokens, completionTokens, reasoningTokens, durationMs);
            return new AgentTurnReply(content, toolCalls, resolvedModel, finishReason,
                    promptTokens, completionTokens, reasoningTokens, durationMs);
        } catch (ModelGatewayException error) {
            throw error;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ModelGatewayException("PROVIDER_INTERRUPTED", "模型请求已中断。");
        } catch (IOException error) {
            long durationMs = (System.nanoTime() - startedNs) / 1_000_000L;
            log.warn("LLM IO failure model={} durationMs={} error={}", model, durationMs, error.getClass().getSimpleName());
            throw new ModelGatewayException("PROVIDER_UNAVAILABLE", "暂时无法连接云端模型，输入已经保留。");
        }
    }

    private HttpResponse<String> sendWithTransientRetry(String body) throws IOException, InterruptedException {
        IOException lastIo = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(timeout)
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + apiKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (attempt == 0 && TRANSIENT_STATUS.contains(response.statusCode())) {
                    Thread.sleep(1200);
                    continue;
                }
                return response;
            } catch (IOException io) {
                lastIo = io;
                if (attempt == 0) {
                    Thread.sleep(1200);
                }
            }
        }
        throw lastIo;
    }

    private List<Map<String, Object>> serializeMessages(List<ChatMessage> messages) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (messages == null) return out;
        for (ChatMessage msg : messages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", msg.role());
            if ("assistant".equals(msg.role()) && msg.toolCalls() != null && !msg.toolCalls().isEmpty()) {
                item.put("content", msg.content() == null || msg.content().isBlank() ? null : msg.content());
                List<Map<String, Object>> wireCalls = new ArrayList<>(msg.toolCalls().size());
                for (ToolCall tc : msg.toolCalls()) {
                    wireCalls.add(Map.of(
                            "id", tc.id(),
                            "type", "function",
                            "function", Map.of("name", tc.name(), "arguments", tc.arguments() == null ? "{}" : tc.arguments())
                    ));
                }
                item.put("tool_calls", wireCalls);
            } else if ("tool".equals(msg.role())) {
                item.put("tool_call_id", msg.toolCallId() == null ? "call_0" : msg.toolCallId());
                if (msg.name() != null && !msg.name().isBlank()) {
                    item.put("name", msg.name());
                }
                item.put("content", msg.content() == null ? "{}" : msg.content());
            } else {
                item.put("content", msg.content() == null ? "" : msg.content());
            }
            out.add(item);
        }
        return out;
    }

    private List<ToolCall> parseToolCalls(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray() || arrayNode.isEmpty()) {
            return List.of();
        }
        List<ToolCall> calls = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            String id = item.path("id").asText("");
            if (id.isBlank()) id = "call_" + UUID.randomUUID().toString().substring(0, 8);
            JsonNode fn = item.path("function");
            String name = fn.path("name").asText("").strip();
            JsonNode argsNode = fn.path("arguments");
            String args = argsNode.isTextual() ? argsNode.asText() : argsNode.toString();
            if (!name.isEmpty()) {
                calls.add(new ToolCall(id, name, args == null || args.isBlank() ? "{}" : args));
            }
        }
        return List.copyOf(calls);
    }
}
