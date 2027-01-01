
package edu.cloudcomputing26.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;

public class CheckTokenIsValid implements RequestHandler<String, Boolean> {

    private static final String WARMUP_SENTINEL =
            "__cloud26-warmup-ping__";

    @Override
    public Boolean handleRequest(String submittedToken, Context context) {

        // Handle EventBridge warm-up invocation.
        // Never authenticate the warm-up sentinel.
        if (WARMUP_SENTINEL.equals(submittedToken)) {
            return false;
        }

        // Original authentication logic.
        String correctToken = System.getenv("TOKEN");

        return correctToken != null
                && correctToken.equals(submittedToken);
    }
}
