
package edu.cloudcomputing26.lambda;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.SfnException;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;
import software.amazon.awssdk.services.sfn.model.StartExecutionResponse;

/** Authenticates the request and starts the compensating delete workflow. */
public class DeleteObjectFunction implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final String BUCKET_NAME = "cloud26-duyvo-bucket";
    private static final String STATE_MACHINE_ARN =
            "arn:aws:states:us-east-2:320621414688:stateMachine:Cloud26DBDeleteStateMachine";
    private static final Region REGION = Region.US_EAST_2;
    private static final long POLL_INTERVAL_MILLIS = 500;
    private static final int MAX_POLL_ATTEMPTS = 40;

    private static final SfnClient SFN = SfnClient.builder()
            .region(REGION)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    @Override
    public APIGatewayV2HTTPResponse handleRequest(
            APIGatewayV2HTTPEvent event, Context context) {

        // EventBridge warm-up invocation: no HTTP request context.
        // Do not start the delete workflow for this event.
        if (event == null || event.getRequestContext() == null) {
            AuthCheck.warmUp();
            return null;
        }

        if (Cors.isPreflight(event)) {
            return Cors.preflightResponse();
        }

        if (!"POST".equalsIgnoreCase(
                event.getRequestContext().getHttp().getMethod())) {
            return response(405, "Method not allowed.");
        }

        if (!AuthCheck.isAuthorized(event.getHeaders())) {
            return response(401, "Missing or incorrect token.");
        }

        Map<String, String> query = event.getQueryStringParameters();
        String key = query == null ? null : query.get("key");

        if (key == null || key.isBlank()) {
            return response(400, "Missing key query parameter.");
        }

        // The backup key is unique per request. Keep the original key after
        // the prefix so it can be restored exactly, including nested S3 key paths.
        String requestId = UUID.randomUUID().toString();
        String backupKey = "_cloud26-delete-backups/" + requestId + "/" + key;
        String copySource = BUCKET_NAME + "/" + encodeS3Key(key);
        String restoreCopySource = BUCKET_NAME + "/" + encodeS3Key(backupKey);

        String input = "{"
                + "\"bucketName\":\"" + json(BUCKET_NAME) + "\","
                + "\"fileKey\":\"" + json(key) + "\","
                + "\"backupKey\":\"" + json(backupKey) + "\","
                + "\"copySource\":\"" + json(copySource) + "\","
                + "\"restoreCopySource\":\"" + json(restoreCopySource) + "\""
                + "}";

        final String executionArn;

        try {
            StartExecutionResponse started = SFN.startExecution(
                    StartExecutionRequest.builder()
                            .stateMachineArn(STATE_MACHINE_ARN)
                            .name(requestId)
                            .input(input)
                            .build());

            executionArn = started.executionArn();

        } catch (SfnException e) {
            context.getLogger().log(
                    "Could not start delete workflow: " + e.getMessage());

            return response(
                    500,
                    "Could not start the delete workflow. No deletion was requested.");
        }

        for (int attempt = 1; attempt <= MAX_POLL_ATTEMPTS; attempt++) {
            try {
                DescribeExecutionResponse status = SFN.describeExecution(
                        DescribeExecutionRequest.builder()
                                .executionArn(executionArn)
                                .build());

                if (status.status() == ExecutionStatus.SUCCEEDED) {
                    return response(200, "File and note deleted successfully.");
                }

                if (status.status() != ExecutionStatus.RUNNING) {
                    context.getLogger().log(
                            "Delete workflow ended with " + status.status()
                                    + "; execution=" + executionArn
                                    + "; cause=" + status.cause());

                    return response(
                            500,
                            "Delete workflow failed. Check Step Functions execution: "
                                    + executionArn);
                }

                Thread.sleep(POLL_INTERVAL_MILLIS);

            } catch (SfnException e) {
                context.getLogger().log(
                        "Could not check delete workflow: " + e.getMessage());

                return response(
                        500,
                        "Could not check the delete workflow. Execution: "
                                + executionArn);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        return response(
                504,
                "Delete workflow is still running. Check Step Functions execution: "
                        + executionArn);
    }

    /** URL-encodes each key segment while retaining slash separators for S3 CopySource. */
    private static String encodeS3Key(String key) {
        String[] segments = key.split("/", -1);
        StringBuilder encoded = new StringBuilder();

        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                encoded.append('/');
            }

            encoded.append(
                    URLEncoder.encode(segments[i], StandardCharsets.UTF_8)
                            .replace("+", "%20"));
        }

        return encoded.toString();
    }

    private static String json(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);

        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);

            switch (c) {
                case '\\' -> escaped.append("\\\\");
                case '\"' -> escaped.append("\\\"");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }

        return escaped.toString();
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
