package com.skatingcoach.gateway;

import com.skatingcoach.gateway.AgentChatModels.AgentTurnReply;
import com.skatingcoach.gateway.AgentChatModels.ChatMessage;
import com.skatingcoach.gateway.AgentChatModels.ToolSpec;
import java.util.List;

public interface LanguageModelGateway {
    boolean available();

    ModelReply generate(String systemInstruction, String userInput);

    default boolean supportsToolLoop() {
        return false;
    }

    default AgentTurnReply chat(List<ChatMessage> messages, List<ToolSpec> tools, boolean preferJsonObject) {
        String system = "";
        StringBuilder user = new StringBuilder();
        if (messages != null) {
            for (ChatMessage msg : messages) {
                if ("system".equals(msg.role()) && system.isEmpty()) {
                    system = msg.content() == null ? "" : msg.content();
                } else if (msg.content() != null && !msg.content().isBlank()) {
                    if (user.length() > 0) user.append("\n\n");
                    user.append("[").append(msg.role()).append("]\n").append(msg.content());
                }
            }
        }
        long started = System.nanoTime();
        ModelReply reply = generate(system, user.toString());
        long durationMs = (System.nanoTime() - started) / 1_000_000L;
        return new AgentTurnReply(reply.text(), List.of(), reply.model(), "stop",
                reply.inputTokens(), reply.outputTokens(), 0L, durationMs);
    }
}
