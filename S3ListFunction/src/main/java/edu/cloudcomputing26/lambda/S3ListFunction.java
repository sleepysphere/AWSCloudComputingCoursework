
package edu.cloudcomputing26.lambda;

import java.util.Map;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * Lists S3 objects and retrieves their English and Vietnamese notes
 * from DynamoDB (table FileNotes, partition key "fileKey").
 *
 * Both notes are retrieved using one GetItem request per object.
 *
 * Lambda keeps this class warm between invocations, so clients
 * are initialized once and reused.
 */
public class S3ListFunction implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final String BUCKET_NAME = "cloud26-duyvo-bucket";

    private static final String TABLE_NAME = "FileNotes";

    private static final String BACKUP_PREFIX =
            "_cloud26-delete-backups/";

    private static final S3Client S3 = S3Client.builder()
            .region(Region.US_EAST_2)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    private static final DynamoDbClient DYNAMO_DB = DynamoDbClient.builder()
            .region(Region.US_EAST_2)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    @Override
    public APIGatewayV2HTTPResponse handleRequest(
            APIGatewayV2HTTPEvent event, Context context) {

        // Handle EventBridge warm-up invocation.
        // Real Function URL requests contain a request context.
        if (event == null || event.getRequestContext() == null) {
            AuthCheck.warmUp();
            return null;
        }

        if (Cors.isPreflight(event)) {
            return Cors.preflightResponse();
        }

        if (!AuthCheck.isAuthorized(event.getHeaders())) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(401)
                    .withHeaders(Cors.HEADERS)
                    .withBody("Missing or incorrect token.")
                    .build();
        }

        try {

            ListObjectsV2Request listRequest = ListObjectsV2Request.builder()
                    .bucket(BUCKET_NAME)
                    .build();

            ListObjectsV2Response listResponse =
                    S3.listObjectsV2(listRequest);

            StringBuilder json = new StringBuilder("[");
            boolean first = true;

            for (S3Object object : listResponse.contents()) {

                // Exclude objects used as temporary delete backups.
                if (object.key().startsWith(BACKUP_PREFIX)) {
                    continue;
                }

                if (!first) {
                    json.append(",");
                }

                first = false;

                // Retrieve both English and Vietnamese notes.
                Map<String, String> notes = notesFor(object.key());

                json.append("{")
                        .append("\"key\":\"")
                        .append(escapeJson(object.key()))
                        .append("\",")
                        .append("\"size\":")
                        .append(object.size())
                        .append(",")
                        .append("\"lastModified\":\"")
                        .append(object.lastModified())
                        .append("\",")
                        .append("\"note\":\"")
                        .append(escapeJson(notes.get("note")))
                        .append("\",")
                        .append("\"noteVi\":\"")
                        .append(escapeJson(notes.get("noteVi")))
                        .append("\"")
                        .append("}");
            }

            json.append("]");

            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(200)
                    .withHeaders(Cors.headersWith(
                            "content-type",
                            "application/json;charset=UTF-8"))
                    .withBody(json.toString())
                    .build();

        } catch (S3Exception e) {

            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(500)
                    .withHeaders(Cors.HEADERS)
                    .withBody("S3 error: "
                            + e.awsErrorDetails().errorMessage()
                            + " (status " + e.statusCode() + ")")
                    .build();
        }
    }

    /**
     * Escapes special characters for JSON strings.
     */
    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"");
    }

    /**
     * Retrieves both English and Vietnamese notes for an S3 object
     * using a single DynamoDB GetItem request.
     */
    private static Map<String, String> notesFor(String key) {

        GetItemRequest getRequest = GetItemRequest.builder()
                .tableName(TABLE_NAME)
                .key(Map.of(
                        "fileKey",
                        AttributeValue.fromS(key)))
                .build();

        GetItemResponse getResponse = DYNAMO_DB.getItem(getRequest);

        if (!getResponse.hasItem()) {
            return Map.of(
                    "note", "",
                    "noteVi", "");
        }

        AttributeValue note = getResponse.item().get("note");
        AttributeValue noteVi = getResponse.item().get("noteVi");

        return Map.of(
                "note", note == null ? "" : note.s(),
                "noteVi", noteVi == null ? "" : noteVi.s());
    }
}
