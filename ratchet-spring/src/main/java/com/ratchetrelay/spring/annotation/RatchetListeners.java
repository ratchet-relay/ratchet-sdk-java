package com.ratchetrelay.spring.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Holds several {@link RatchetListener}s on one method; Java adds it when the annotation is repeated.
 */
@Target({ ElementType.METHOD, ElementType.ANNOTATION_TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RatchetListeners {

    /**
     * The listeners.
     *
     * @return the annotations
     */
    RatchetListener[] value();
}
