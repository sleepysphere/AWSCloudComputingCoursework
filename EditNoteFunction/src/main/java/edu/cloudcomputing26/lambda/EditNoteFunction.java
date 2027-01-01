
package edu.cloudcomputing26.lambda;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;
import software.amazon.awssdk.services.lambda.model.InvocationType;

import software.amazon.awssdk.core.SdkBytes;

import com.fasterxml.jackson.databind.ObjectMapper;

public class EditNoteFunction implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final String TABLE_NAME = "FileNotes";
    private static final String TRANSLATION_FUNCTION = "Cloud26DBTranslate";
    private static final Region REGION = Region.US_EAST_2;

    private static final DynamoDbClient DYNAMO = DynamoDbClient.builder()
            .region(REGION)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    private static final LambdaClient LAMBDA = LambdaClient.builder()
            .region(REGION)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public APIGatewayV2HTTPResponse handleRequest(
            APIGatewayV2HTTPEvent event, Context context) {

        // EventBridge warm-up invocation: no HTTP request context.
        if (event == null || event.getRequestContext() == null) {
            AuthCheck.warmUp();
            return null;
        }

        if (Cors.isPreflight(event)) {
            return Cors.preflightResponse();
        }

        if (!AuthCheck.isAuthorized(event.getHeaders())) {
            return response(401, "Missing or incorrect token.");
        }

        Map<String, String> query = event.getQueryStringParameters();
        String key = query == null ? null : query.get("key");

        if (key == null || key.isBlank()) {
            return response(400, "Missing key query parameter.");
        }

        String body = event.getBody();

        if (body == null) {
            return response(400, "Request body must contain the new note.");
        }

        final String note;

        try {
            note = Boolean.TRUE.equals(event.getIsBase64Encoded())
                    ? new String(Base64.getDecoder().decode(body), StandardCharsets.UTF_8)
                    : body;
        } catch (IllegalArgumentException e) {
            return response(400, "Request body is not valid Base64.");
        }

        try {
            // Update English note and invalidate the previous translation.
            DYNAMO.updateItem(UpdateItemRequest.builder()
                    .tableName(TABLE_NAME)
                    .key(Map.of(
                            "fileKey",
                            AttributeValue.builder().s(key).build()))
                    .updateExpression("SET #note = :note, #noteVi = :empty")
                    .conditionExpression("attribute_exists(fileKey)")
                    .expressionAttributeNames(Map.of(
                            "#note", "note",
                            "#noteVi", "noteVi"))
                    .expressionAttributeValues(Map.of(
                            ":note", AttributeValue.builder().s(note).build(),
                            ":empty", AttributeValue.builder().s("").build()))
                    .build());

        } catch (ConditionalCheckFailedException e) {
            return response(404, "No note record exists for the requested file.");

        } catch (DynamoDbException e) {
            context.getLogger().log("DynamoDB update failed: " + e.getMessage());
            return response(500, "DynamoDB error while updating the note.");
        }

        // Empty notes do not need translation.
        if (note.isBlank()) {
            return response(200,
                    "Note updated. Translation skipped because the note is empty.");
        }

        // Invoke the translator asynchronously.
        try {
            String payload = MAPPER.writeValueAsString(Map.of(
                    "fileKey", key,
                    "note", note
            ));

            LAMBDA.invoke(InvokeRequest.builder()
                    .functionName(TRANSLATION_FUNCTION)
                    .invocationType(InvocationType.EVENT)
                    .payload(SdkBytes.fromUtf8String(payload))
                    .build());

            return response(200, "Note updated. Vietnamese translation started.");

        } catch (Exception e) {
            context.getLogger().log(
                    "Note updated, but translation dispatch failed: " + e.getMessage());

            return response(200,
                    "Note updated, but translation could not be started. Check Lambda logs.");
        }
    }

    private static APIGatewayV2HTTPResponse response(int status, String body) {
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(status)
                .withHeaders(Cors.headersWith(
                        "content-type", "text/plain; charset=utf-8"))
                .withBody(body)
                .build();
    }
}
