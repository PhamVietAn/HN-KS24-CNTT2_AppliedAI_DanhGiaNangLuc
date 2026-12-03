package vn.rikkei.libra.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.libra.common.BusinessException;

/**
 * Gọi API Chat Completions kiểu OpenAI. Cấu hình lấy từ llm.* (biến môi trường LLM_*).
 * Không bao giờ ghi khoá API ra log hay nội dung lỗi.
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    static final long MAX_RETRY_AFTER_MS = 3_000;
    static final long DEFAULT_RETRY_AFTER_MS = 1_000;

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final ObjectMapper om;
    private final HttpClient http;

    public LlmClient(@Value("${llm.base-url}") String baseUrl,
                     @Value("${llm.api-key:}") String apiKey,
                     @Value("${llm.model}") String model,
                     @Value("${llm.timeout-seconds:20}") int timeoutSeconds,
                     ObjectMapper om) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        this.baseUrl = url;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 20;
        this.om = om;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(this.timeoutSeconds))
                .build();
    }

    public String model() {
        return model;
    }

    /**
     * Gửi một lượt hỏi, trả về choices[0].message.content (có thể null nếu thiếu).
     * Lỗi mạng, quá thời gian, mã HTTP lỗi: ném 503 AI_UNAVAILABLE. Riêng 429: chờ rồi thử lại một lần.
     */
    public String chat(String systemPrompt, String userPrompt) {
        HttpResponse<String> res = send(systemPrompt, userPrompt);
        if (res.statusCode() == 429) {
            long waitMs = retryAfterMs(res);
            log.warn("LLM trả 429, chờ {} ms rồi thử lại một lần", waitMs);
            sleep(waitMs);
            res = send(systemPrompt, userPrompt);
        }
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            String body = res.body() == null ? "" : res.body().replaceAll("\\s+", " ");
            log.warn("LLM trả mã HTTP {} (base-url={}, model={}): {}", res.statusCode(), baseUrl, model,
                    body.length() > 300 ? body.substring(0, 300) : body);
            throw unavailable();
        }
        try {
            JsonNode content = om.readTree(res.body())
                    .path("choices").path(0).path("message").path("content");
            return content.isTextual() ? content.asText() : null;
        } catch (IOException | RuntimeException e) {
            // HTTP 200 nhưng thân không phải JSON Chat Completions: coi là nội dung không dùng được.
            return null;
        }
    }

    private HttpResponse<String> send(String systemPrompt, String userPrompt) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("temperature", 0.2);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)));
            body.put("response_format", Map.of("type", "json_object"));

            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(om.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            // Giới hạn cứng cho cả lần gọi (kể cả đọc body chậm), không để request treo.
            CompletableFuture<HttpResponse<String>> f =
                    http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            try {
                return f.get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                f.cancel(true);
                log.warn("Gọi LLM quá {} giây", timeoutSeconds);
                throw unavailable();
            } catch (ExecutionException e) {
                log.warn("Không gọi được LLM: {}", e.getCause() == null ? "?" : e.getCause().getClass().getSimpleName());
                throw unavailable();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Gồm HttpTimeoutException, ConnectException, URL cấu hình sai... Chỉ log loại lỗi, không log khoá.
            log.warn("Không gọi được LLM: {}", e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    static long retryAfterMs(HttpResponse<?> res) {
        return res.headers().firstValue("Retry-After").map(v -> {
            try {
                double seconds = Double.parseDouble(v.trim());
                return Math.min(MAX_RETRY_AFTER_MS, Math.max(0L, (long) (seconds * 1000)));
            } catch (NumberFormatException e) {
                return DEFAULT_RETRY_AFTER_MS; // dạng ngày HTTP hoặc giá trị lạ
            }
        }).orElse(DEFAULT_RETRY_AFTER_MS);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    static BusinessException unavailable() {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                "Dịch vụ AI tạm thời không phản hồi");
    }
}
