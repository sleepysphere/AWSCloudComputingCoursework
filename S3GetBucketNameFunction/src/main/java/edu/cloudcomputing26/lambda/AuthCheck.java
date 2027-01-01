
package edu.cloudcomputing26.lambda;

import java.nio.charset.StandardCharsets;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;
import software.amazon.awssdk.services.lambda.model.InvokeResponse;

/**
 * Same job as s3-v5-webapp's AuthConfig, moved here: take a submitted
 * token, ask the "CheckTokenIsValid" Lambda function whether it's
 * correct, and return whatever it says.
 */
final class AuthCheck {

    private static final String FUNCTION_NAME = "CheckTokenIsValid";
    private static final Region REGION = Region.US_EAST_2;
    private static final String HEADER_NAME = "authorization";
    private static final String HEADER_PREFIX = "Bearer ";

    // Special token used only for warm-up invocations.
    private static final String WARMUP_SENTINEL =
            "__cloud26-warmup-ping__";

    private static final LambdaClient CLIENT = LambdaClient.builder()
            .region(REGION)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    static boolean isAuthorized(java.util.Map<String, String> headers) {
        if (headers == null) {
            return false;
        }

        String header = headers.get(HEADER_NAME);

        if (header == null || !header.startsWith(HEADER_PREFIX)) {
            return false;
        }

        return isAuthorized(header.substring(HEADER_PREFIX.length()));
    }

    static boolean isAuthorized(String submittedToken) {
        String jsonPayload = "\"" + submittedToken.replace("\"", "\\\"") + "\"";

        InvokeRequest invokeRequest = InvokeRequest.builder()
                .functionName(FUNCTION_NAME)
                .payload(SdkBytes.fromUtf8String(jsonPayload))
                .build();

        InvokeResponse invokeResponse = CLIENT.invoke(invokeRequest);

        // Fail closed: a broken/misconfigured CheckTokenIsValid
        // locks everyone out rather than letting everyone in.
        if (invokeResponse.functionError() != null) {
            return false;
        }

        String responseJson = invokeResponse.payload()
                .asString(StandardCharsets.UTF_8).trim();

        return "true".equals(responseJson);
    }

    /**
     * Invokes CheckTokenIsValid with a special sentinel.
     * The authentication Lambda rejects this sentinel, but the
     * invocation helps warm the LambdaClient connection.
     */
    static void warmUp() {
        isAuthorized(WARMUP_SENTINEL);
    }

    private AuthCheck() {
        // no instances
    }
}
