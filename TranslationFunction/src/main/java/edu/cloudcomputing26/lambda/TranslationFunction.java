
package edu.cloudcomputing26.lambda;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

public class TranslationFunction {

    private static final String TABLE_NAME = "FileNotes";
    private static final String REGION = "us-east-2";
    private static final String OPENROUTER_URL =
            "https://openrouter.ai/api/v1/chat/completions";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final DynamoDbClient DYNAMODB =
            DynamoDbClient.builder()
                    .region(software.amazon.awssdk.regions.Region.US_EAST_2)
                    .build();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public Map<String, Object> handleRequest(
            Map<String, Object> event,
            com.amazonaws.services.lambda.runtime.Context context) {

        String fileKey = String.valueOf(event.getOrDefault("fileKey", ""));
        String note = String.valueOf(event.getOrDefault("note", ""));

        if (fileKey.isBlank() || note.isBlank()) {
            return Map.of("status", "SKIPPED",
                          "reason", "Missing fileKey or note");
        }

        if (note.length() > 10000) {
            throw new IllegalArgumentException("Note is too long");
        }

        String apiKey = System.getenv("OPENROUTER_API_KEY");

        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "OPENROUTER_API_KEY environment variable is missing");
        }

        try {
            Map<String, Object> requestBody = Map.of(
                    "model", "openrouter/free",
                    "temperature", 0.2,
                    "max_tokens", 2048,
                    "messages", new Object[]{
                            Map.of(
                                    "role", "system",
                                    "content", "Translate the user's text into natural, accurate Vietnamese. Preserve meaning, formatting, names, and technical terms. Return only the Vietnamese translation."
                            ),
                            Map.of("role", "user", "content", note)
                    }
            );

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(OPENROUTER_URL))
                    .timeout(Duration.ofSeconds(25))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            MAPPER.writeValueAsString(requestBody)))
                    .build();

            HttpResponse<String> response = HTTP.send(
                    request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() < 200 ||
                    response.statusCode() >= 300) {
                throw new IllegalStateException(
                        "OpenRouter returned HTTP " + response.statusCode()
                );
            }

            JsonNode json = MAPPER.readTree(response.body());
            JsonNode content = json.path("choices")
                    .path(0).path("message").path("content");

            if (!content.isTextual() || content.asText().isBlank()) {
                throw new IllegalStateException(
                        "OpenRouter returned an empty translation");
            }

            String translated = content.asText().trim();

            Map<String, String> names = Map.of(
                    "#note", "note",
                    "#noteVi", "noteVi"
            );

            Map<String, AttributeValue> values = new HashMap<>();
            values.put(":translation",
                    AttributeValue.builder().s(translated).build());
            values.put(":original",
                    AttributeValue.builder().s(note).build());

            UpdateItemRequest update = UpdateItemRequest.builder()
                    .tableName(TABLE_NAME)
                    .key(Map.of(
                            "fileKey",
                            AttributeValue.builder().s(fileKey).build()
                    ))
                    .updateExpression("SET #noteVi = :translation")
                    .conditionExpression(
                            "attribute_exists(fileKey) AND #note = :original")
                    .expressionAttributeNames(names)
                    .expressionAttributeValues(values)
                    .build();

            try {
                DYNAMODB.updateItem(update);
            } catch (ConditionalCheckFailedException e) {
                return Map.of(
                        "status", "SKIPPED",
                        "reason", "Note changed or file was deleted"
                );
            }

            return Map.of("status", "TRANSLATED", "fileKey", fileKey);

        } catch (Exception e) {
            context.getLogger().log(
                    "Translation failed: " + e.getMessage());
            throw new RuntimeException("Translation failed", e);
        }
    }
}
