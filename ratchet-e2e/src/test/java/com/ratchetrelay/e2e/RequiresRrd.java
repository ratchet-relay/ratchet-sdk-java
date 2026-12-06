package com.ratchetrelay.e2e;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Skips the test class when no server build is found ({@code LocalRrd.isAvailable()}), so a build
 * without the server binaries still passes. The tests run when the binaries are there.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(RrdCondition.class)
public @interface RequiresRrd {

    /** Also needs the {@code rr_protobuf} extension ({@code LocalRrd.isProtobufAvailable()}). */
    boolean protobuf() default false;
}
