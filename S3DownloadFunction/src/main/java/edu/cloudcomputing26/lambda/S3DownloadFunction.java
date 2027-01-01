
package edu.cloudcomputing26.lambda;

import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Downloads an object from S3 through the Lambda Function URL.
 *
 * GET <function URL>?key=example.txt
 *
 * The response body is Base64-encoded because Lambda Function URLs
 * use the API Gateway v2 response format for binary data.
 *
 * CORS is handled by the AWS Lambda Function URL configuration.
 * This class must NOT add its own Access-Control-Allow-* headers,
 * otherwise duplicate CORS headers can be returned to the browser.
 */
public class S3DownloadFunction
        implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    /** Must match the bucket used by the other functions. */
    private static final String BUCKET_NAME = "cloud26-duyvo-bucket";

    private static final S3Client S3 = S3Client.builder()
            .region(Region.US_EAST_2)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    @Override
    public APIGatewayV2HTTPResponse handleRequest(
            APIGatewayV2HTTPEvent event,
            Context context) {

        // Handle EventBridge warm-up invocation.
        // Real Function URL requests contain a request context.
        if (event == null || event.getRequestContext() == null) {
            AuthCheck.warmUp();
            return null;
        }

        // Handle browser CORS preflight.
        if (Cors.isPreflight(event)) {
            return Cors.preflightResponse();
        }

        // Validate the Bearer token.
        if (!AuthCheck.isAuthorized(event.getHeaders())) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(401)
                    .withHeaders(Cors.HEADERS)
                    .withBody("Missing or incorrect token.")
                    .build();
        }

        // Get the requested S3 object key.
        Map<String, String> queryParams =
                event.getQueryStringParameters();

        String key = (queryParams == null)
                ? null
                : queryParams.get("key");

        if (key == null || key.isBlank()) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(400)
                    .withHeaders(Cors.HEADERS)
                    .withBody(
                            "Missing 'key' query parameter. "
                                    + "Try: ?key=<object-key>")
                    .build();
        }

        try {

            // Build the S3 GetObject request.
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(BUCKET_NAME)
                    .key(key)
                    .build();

            // Retrieve the complete object from S3.
            ResponseBytes<GetObjectResponse> objectBytes =
                    S3.getObjectAsBytes(getRequest);

            // Use the object's content type if available.
            String contentType =
                    objectBytes.response().contentType();

            if (contentType == null || contentType.isBlank()) {
                contentType = "application/octet-stream";
            }

            /*
             * These are application-level response headers only.
             *
             * Do NOT add:
             *   Access-Control-Allow-Origin
             *   Access-Control-Allow-Headers
             *   Access-Control-Allow-Methods
             *
             * Those are handled by the Lambda Function URL CORS
             * configuration.
             */
            Map<String, String> responseHeaders = new HashMap<>();

            responseHeaders.put(
                    "content-type",
                    contentType);

            responseHeaders.put(
                    "content-disposition",
                    "inline; filename=\"" + key + "\"");

            /*
             * Binary response:
             *
             * Lambda Function URLs use the API Gateway v2 response
             * format. The body must therefore be Base64-encoded and
             * marked as Base64-encoded.
             */
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(200)
                    .withHeaders(responseHeaders)
                    .withIsBase64Encoded(true)
                    .withBody(
                            Base64.getEncoder()
                                    .encodeToString(
                                            objectBytes.asByteArray()))
                    .build();

        } catch (NoSuchKeyException e) {

            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(404)
                    .withHeaders(Cors.HEADERS)
                    .withBody(
                            "No object with key \""
                                    + key
                                    + "\" in this bucket.")
                    .build();

        } catch (S3Exception e) {

            String errorMessage =
                    e.awsErrorDetails() != null
                            ? e.awsErrorDetails().errorMessage()
                            : e.getMessage();

            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(500)
                    .withHeaders(Cors.HEADERS)
                    .withBody(
                            "S3 error: "
                                    + errorMessage
                                    + " (status "
                                    + e.statusCode()
                                    + ")")
                    .build();
        }
    }
}
