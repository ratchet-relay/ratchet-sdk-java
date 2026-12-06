package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicOptions;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class RatchetTopicTest {

    @Test
    void ofNameUsesTheServerDefaults() {
        RatchetTopic topic = RatchetTopic.of("orders");
        assertThat(topic.name()).isEqualTo("orders");
        assertThat(topic.options().partitions()).isZero();
        assertThat(topic.options().retention().isServerDefault()).isTrue();
    }

    @Test
    void keepsTheOptions() {
        TopicOptions options = TopicOptions.builder().partitions(8).build();
        assertThat(RatchetTopic.of("orders", options).options()).isSameAs(options);
    }

    @Test
    void refusesAnEmptyOrMissingName() {
        assertThatThrownBy(() -> RatchetTopic.of("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RatchetTopic.of(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RatchetTopic.of("orders", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void equalsByNameAndWhatTheOptionsHold() {
        TopicOptions a =
                TopicOptions.builder()
                        .partitions(8)
                        .retention(Retention.of(Duration.ofHours(1)))
                        .build();
        TopicOptions b =
                TopicOptions.builder()
                        .partitions(8)
                        .retention(Retention.of(Duration.ofHours(1)))
                        .build();
        assertThat(RatchetTopic.of("orders", a))
                .isEqualTo(RatchetTopic.of("orders", b))
                .hasSameHashCodeAs(RatchetTopic.of("orders", b));
        assertThat(RatchetTopic.of("orders", a)).isNotEqualTo(RatchetTopic.of("orders"));
        assertThat(RatchetTopic.of("orders", a)).isNotEqualTo(RatchetTopic.of("billing", a));
    }
}
