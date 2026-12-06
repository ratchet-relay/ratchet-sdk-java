package com.ratchetrelay.e2e;

import com.ratchetrelay.test.LocalRrd;
import java.util.Optional;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

/** The condition behind {@link RequiresRrd}. */
public final class RrdCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        Optional<RequiresRrd> needs =
                context.getElement().map(e -> e.getAnnotation(RequiresRrd.class));

        if (!needs.isPresent()) {
            return ConditionEvaluationResult.enabled("no @RequiresRrd");
        }

        if (!LocalRrd.isAvailable()) {
            return ConditionEvaluationResult.disabled(
                    "no rrd or rr_certgen: build the server, or set"
                            + " -Dratchet.server (or -Dratchet.rrd and -Dratchet.certgen)");
        }

        if (needs.get().protobuf() && !LocalRrd.isProtobufAvailable()) {
            return ConditionEvaluationResult.disabled(
                    "no rr_protobuf.so: build the server, or set -Dratchet.protobuf");
        }

        return ConditionEvaluationResult.enabled("server binaries found");
    }
}
