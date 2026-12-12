package aigods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Talks to the AI model. Supports Claude through the Anthropic Messages API and any
 * OpenAI-compatible server (Ollama, LM Studio, llama.cpp). Plain HTTP is used so the
 * plugin jar needs no bundled libraries and both backends share one code path.
 */
final class Brain {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String provider;
    private final String anthropicKey;
    private final String anthropicModel;
    private final String openaiBase;
    private final String openaiKey;
    private final String openaiModel;
    private final int maxTokens;
    private final int timeoutSeconds;

    Brain(ConfigurationSection c) {
        provider = c.getString("provider", "anthropic");
        anthropicKey = c.getString("anthropic.api-key", "");
        anthropicModel = c.getString("anthropic.model", "claude-haiku-5-5");
        String base = c.getString("openai-compatible.base-url", "http://localhost:11434/v1");
        openaiBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        openaiKey = c.getString("openai-compatible.api-key", "");
        openaiModel = c.getString("openai-compatible.model", "qwen");
        maxTokens = c.getInt("max-reply-tokens", 500);
        timeoutSeconds = c.getInt("timeout-seconds", 40);
    }

    /** Null when ready, otherwise a short reason the brain cannot be used. */
    String problem() {
        if (provider.equals("anthropic") && (anthropicKey.isBlank() || anthropicKey.startsWith("PASTE"))) {
            return "no Anthropic API key in config.yml";
        }
        return null;
    }

    /** Sends one request and completes with the model's raw text reply. */
    CompletableFuture<String> ask(String system, String user) {
        return provider.equals("anthropic") ? askAnthropic(system, user) : askOpenAi(system, user);
    }

    /**
     * How to ask this model not to think before answering, which keeps replies fast and cheap.
     * Models differ: some take "disabled", some take "between_tools", and for the rest the field
     * is left out so the model uses its default.
     */
    private String thinkingOffType() {
        if (anthropicModel.contains("haiku")) {
            return "disabled";
        }
        if (anthropicModel.contains("sonnet-5-5")) {
            return "between_tools";
        }
        return null;
    }

    private CompletableFuture<String> askAnthropic(String system, String user) {
        return sendAnthropic(system, user, thinkingOffType()).thenCompose(resp -> {
            // If the model rejects the thinking setting, retry once with the model's default.
            if (resp.statusCode() == 400 && resp.body() != null && resp.body().contains("thinking")) {
                return sendAnthropic(system, user, null);
            }
            return CompletableFuture.completedFuture(resp);
        }).thenApply(resp -> {
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("Anthropic API returned " + resp.statusCode() + ": " + shorten(resp.body()));
            }
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            if (json.has("stop_reason") && !json.get("stop_reason").isJsonNull()
                    && json.get("stop_reason").getAsString().equals("refusal")) {
                throw new IllegalStateException("the model declined this request");
            }
            StringBuilder text = new StringBuilder();
            for (JsonElement block : json.getAsJsonArray("content")) {
                JsonObject b = block.getAsJsonObject();
                if (b.has("type") && b.get("type").getAsString().equals("text")) {
                    text.append(b.get("text").getAsString());
                }
            }
            return text.toString();
        });
    }

    private CompletableFuture<HttpResponse<String>> sendAnthropic(String system, String user, String thinkingType) {
        JsonObject body = new JsonObject();
        body.addProperty("model", anthropicModel);
        body.addProperty("system", system);
        if (thinkingType != null) {
            body.addProperty("max_tokens", maxTokens);
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", thinkingType);
            body.add("thinking", thinking);
        } else {
            // The model may think before answering, and thinking counts toward the limit, so leave room.
            body.addProperty("max_tokens", maxTokens + 3000);
        }
        JsonArray messages = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("role", "user");
        m.addProperty("content", user);
        messages.add(m);
        body.add("messages", messages);

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.anthropic.com/v1/messages"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("content-type", "application/json")
                .header("x-api-key", anthropicKey)
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
    }

    private CompletableFuture<String> askOpenAi(String system, String user) {
        JsonObject body = new JsonObject();
        body.addProperty("model", openaiModel);
        body.addProperty("max_tokens", maxTokens);
        body.addProperty("stream", false);
        JsonArray messages = new JsonArray();
        JsonObject s = new JsonObject();
        s.addProperty("role", "system");
        s.addProperty("content", system);
        messages.add(s);
        JsonObject m = new JsonObject();
        m.addProperty("role", "user");
        m.addProperty("content", user);
        messages.add(m);
        body.add("messages", messages);

        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(openaiBase + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (!openaiKey.isBlank()) {
            req.header("authorization", "Bearer " + openaiKey);
        }
        return http.sendAsync(req.build(), HttpResponse.BodyHandlers.ofString()).thenApply(resp -> {
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("Local model returned " + resp.statusCode() + ": " + shorten(resp.body()));
            }
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            JsonObject message = json.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            JsonElement content = message.get("content");
            return content == null || content.isJsonNull() ? "" : content.getAsString();
        });
    }

    private static String shorten(String s) {
        return s == null ? "" : (s.length() > 600 ? s.substring(0, 600) + "..." : s);
    }
}
