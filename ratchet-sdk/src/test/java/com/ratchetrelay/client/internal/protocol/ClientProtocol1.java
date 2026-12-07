package com.ratchetrelay.client.internal.protocol;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Marks a test of client protocol version 1: a codec test, or a test whose subject is a frame, bit,
 * code or limit of that version. It tags the test {@code protocol-1}, and logs a failure with the
 * version. Retiring version 1 deletes this annotation and every test that carries it; {@link
 * ClientProtocolTestsTest} fails the build until then.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag("protocol-1")
@ExtendWith(ProtocolFailureLog.class)
public @interface ClientProtocol1 {}
