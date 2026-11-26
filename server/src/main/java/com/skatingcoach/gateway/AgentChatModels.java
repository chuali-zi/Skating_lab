package com.skatingcoach.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public final class AgentChatModels {
    private AgentChatModels() {}

    public record ToolSpec(String name, String description, JsonNode parameters) {}

    public record ToolCall(String id, String name, String arguments) {}

    public record ChatMessage(String role, String content, String toolCallId, String name, List<ToolCall> toolCalls) {
        public static ChatMessage system(String content) {
            return new ChatMessage("system", content, null, null, List.of());
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", content, null, null, List.of());
        }

        public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
            return new ChatMessage("assistant", content, null, null, toolCalls == null ? List.of() : List.copyOf(toolCalls));
        }

        public static ChatMessage toolResult(String toolCallId, String toolName, String content) {
            return new ChatMessage("tool", content == null ? "{}" : content, toolCallId, toolName, List.of());
        }
    }

    public record AgentTurnReply(String content, List<ToolCall> toolCalls, String model,
                                 String finishReason, long inputTokens, long outputTokens,
                                 long reasoningTokens, long durationMs) {
        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }
}
