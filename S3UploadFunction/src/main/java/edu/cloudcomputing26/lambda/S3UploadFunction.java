
package edu.cloudcomputing26.lambda;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.net.URLDecoder;
import java.util.Map;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionRequest;
import software.amazon.awssdk.services.sfn.model.DescribeExecutionResponse;
import software.amazon.awssdk.services.sfn.model.ExecutionStatus;
import software.amazon.awssdk.services.sfn.model.SfnException;
import software.amazon.awssdk.services.sfn.model.StartExecutionRequest;
import software.amazon.awssdk.services.sfn.model.StartExecutionResponse;

public class S3UploadFunction
        implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final String BUCKET_NAME =
            "cloud26-duyvo-bucket";

    private static final String STATE_MACHINE_ARN =
            "arn:aws:states:us-east-2:320621414688:stateMachine:Cloud26DBStateMachine";

    private static final long POLL_INTERVAL_MILLIS = 500;

    private static final int MAX_POLL_ATTEMPTS = 20;

    private static final S3Client S3 = S3Client.builder()
            .region(Region.US_EAST_2)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    private static final SfnClient SFN = SfnClient.builder()
            .region(Region.US_EAST_2)
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build();

    @Override
    public APIGatewayV2HTTPResponse handleRequest(
            APIGatewayV2HTTPEvent event,
            Context context) {

        // Handle EventBridge warm-up invocation.
        if (event == null || event.getRequestContext() == null) {
            AuthCheck.warmUp();
            return null;
        }

        // CORS preflight.
        if (Cors.isPreflight(event)) {
            return Cors.preflightResponse();
        }

        // Authentication.
        if (!AuthCheck.isAuthorized(event.getHeaders())) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(401)
                    .withHeaders(Cors.HEADERS)
                    .withBody("Missing or incorrect token.")
                    .build();
        }

        // Get filename.
        Map<String, String> headers = event.getHeaders();

        String key = headers.get("x-filename");

        if (key == null || key.isBlank()) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(400)
                    .withHeaders(Cors.HEADERS)
                    .withBody("Missing X-Filename header.")
                    .build();
        }

        // Get request body.
        String body = event.getBody();

        if (body == null) {
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(400)
                    .withHeaders(Cors.HEADERS)
                    .withBody("No file was submitted.")
                    .build();
        }

        // Decode file.
        byte[] fileBytes =
                Boolean.TRUE.equals(event.getIsBase64Encoded())
                        ? Base64.getDecoder().decode(body)
                        : body.getBytes(StandardCharsets.UTF_8);

        // Get note.
        String encodedNote = headers.get("x-note");

        String note = (encodedNote == null)
                ? ""
                : URLDecoder.decode(
                        encodedNote,
                        StandardCharsets.UTF_8);

        /*
         * PART 1: Upload the actual file to S3.
         * Step Functions handles the note persistence afterward.
         */
        try {
            PutObjectRequest putRequest =
                    PutObjectRequest.builder()
                            .bucket(BUCKET_NAME)
                            .key(key)
                            .build();

            S3.putObject(
                    putRequest,
                    RequestBody.fromBytes(fileBytes));

        } catch (S3Exception e) {

            String errorMessage = e.awsErrorDetails() != null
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

        /*
         * BUILD STEP FUNCTIONS INPUT.
         * Send metadata only, not the actual file bytes.
         */
        String executionInput =
                "{"
                        + "\"fileKey\":\""
                        + escapeJson(key)
                        + "\","
                        + "\"note\":\""
                        + escapeJson(note)
                        + "\","
                        + "\"bucketName\":\""
                        + escapeJson(BUCKET_NAME)
                        + "\""
                        + "}";

        /*
         * START STEP FUNCTIONS EXECUTION.
         */
        String executionArn;

        try {
            StartExecutionResponse startResponse =
                    SFN.startExecution(
                            StartExecutionRequest.builder()
                                    .stateMachineArn(STATE_MACHINE_ARN)
                                    .input(executionInput)
                                    .build());

            executionArn = startResponse.executionArn();

        } catch (SfnException e) {

            String errorMessage = e.awsErrorDetails() != null
                    ? e.awsErrorDetails().errorMessage()
                    : e.getMessage();

            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(500)
                    .withHeaders(Cors.HEADERS)
                    .withBody(
                            "File uploaded, but starting the "
                                    + "save-note workflow failed: "
                                    + errorMessage
                                    + " (status "
                                    + e.statusCode()
                                    + ")")
                    .build();
        }

        /*
         * WAIT FOR STEP FUNCTIONS.
         */
        for (
                int attempt = 1;
                attempt <= MAX_POLL_ATTEMPTS;
                attempt++
        ) {

            DescribeExecutionResponse describeResponse =
                    SFN.describeExecution(
                            DescribeExecutionRequest.builder()
                                    .executionArn(executionArn)
                                    .build());

            // Still running.
            if (describeResponse.status() == ExecutionStatus.RUNNING) {
                try {
                    Thread.sleep(POLL_INTERVAL_MILLIS);

                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }

                continue;
            }

            // SUCCESS.
            if (describeResponse.status() == ExecutionStatus.SUCCEEDED) {
                return APIGatewayV2HTTPResponse.builder()
                        .withStatusCode(200)
                        .withHeaders(Cors.HEADERS)
                        .withBody(
                                "Uploaded successfully.\n"
                                        + "Bucket: "
                                        + BUCKET_NAME
                                        + "\n"
                                        + "Key:    "
                                        + key
                                        + "\n"
                                        + "Size:   "
                                        + fileBytes.length
                                        + " bytes\n"
                                        + "Note:   "
                                        + note
                                        + "\n")
                        .build();
            }

            // WORKFLOW FAILED.
            return APIGatewayV2HTTPResponse.builder()
                    .withStatusCode(500)
                    .withHeaders(Cors.HEADERS)
                    .withBody(
                            "Upload failed: the save-note "
                                    + "workflow ended in status "
                                    + describeResponse.status()
                                    + ".\n\n"
                                    + "The workflow should have "
                                    + "executed its compensating "
                                    + "S3 delete.\n\n"
                                    + "Execution ARN: "
                                    + executionArn)
                    .build();
        }

        // POLLING TIMEOUT.
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(504)
                .withHeaders(Cors.HEADERS)
                .withBody(
                        "File uploaded, but the save-note "
                                + "workflow is taking longer "
                                + "than expected.\n\n"
                                + "Check the execution in the "
                                + "Step Functions console:\n"
                                + executionArn)
                .build();
    }

    private static String escapeJson(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
    }
}
