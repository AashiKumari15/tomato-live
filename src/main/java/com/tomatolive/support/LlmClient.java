package com.tomatolive.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

// Tool calling against any OpenAI-compatible API. Returns null when unavailable, so a template is used.
@Component
public class LlmClient {
    private final String apiKey;
    private final String model;
    private final RestClient http;
    private final OrderTools tools;
    private final ObjectMapper json;

    public LlmClient(@Value("${app.llm.api-key}") String apiKey, @Value("${app.llm.base-url}") String baseUrl,
            @Value("${app.llm.model}") String model, OrderTools tools, ObjectMapper json) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.apiKey = apiKey;
        this.model = model;
        this.tools = tools;
        this.json = json;
    }

    public String answer(long orderId, String question) {
        if (apiKey.isBlank()) {
            return null;
        }
        try {
            List<Object> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content",
                    "You are a food delivery support agent. Call the tools before answering. "
                    + "State only facts returned by the tools. Write the status exactly as returned. Be brief."));
            messages.add(Map.of("role", "user", "content", question));
            boolean usedTool = false;
            for (int turn = 0; turn < 4; turn++) {
                JsonNode reply = http.post().uri("/chat/completions")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("model", model, "messages", messages, "tools", List.of(
                                tool("get_order", "Current status and facts of the customer's order"),
                                tool("get_delay_reason", "Why the order is delayed, if it is"))))
                        .retrieve().body(JsonNode.class);
                JsonNode message = reply.path("choices").path(0).path("message");
                if (!message.path("tool_calls").isArray() || message.path("tool_calls").isEmpty()) {
                    return usedTool ? message.path("content").asText(null) : null; // ungrounded answers are dropped
                }
                messages.add(message);
                for (JsonNode call : message.get("tool_calls")) {
                    Object result = call.path("function").path("name").asText().equals("get_delay_reason")
                            ? Map.of("delay_reason", tools.delayReason(orderId))
                            : tools.getOrder(orderId);
                    messages.add(Map.of("role", "tool", "tool_call_id", call.path("id").asText(),
                            "content", json.writeValueAsString(result)));
                    usedTool = true;
                }
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(LlmClient.class).warn("LLM unavailable: {}", e.getMessage());
        }
        return null;
    }

    private static Map<String, Object> tool(String name, String description) {
        return Map.of("type", "function", "function", Map.of("name", name, "description", description,
                "parameters", Map.of("type", "object", "properties", Map.of())));
    }
}
