package edu.cloudcomputing26.lambda;

import java.util.Map;

import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;

final class Cors {

    static final Map<String, String> HEADERS = Map.of();

    static Map<String, String> headersWith(String key, String value) {
        Map<String, String> combined = new java.util.HashMap<>(HEADERS);
        combined.put(key, value);
        return combined;
    }

    static boolean isPreflight(APIGatewayV2HTTPEvent event) {
        return "OPTIONS".equalsIgnoreCase(
                event.getRequestContext().getHttp().getMethod()
        );
    }

    static APIGatewayV2HTTPResponse preflightResponse() {
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(200)
                .withHeaders(HEADERS)
                .build();
    }

    private Cors() {
    }
}