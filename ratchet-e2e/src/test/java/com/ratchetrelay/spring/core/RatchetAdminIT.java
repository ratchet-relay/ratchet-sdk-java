package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.Encryption;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

@RequiresRrd
class RatchetAdminIT {

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }

        if (rrd != null) {
            rrd.close();
        }
    }

    private static void startContext(RatchetTopic... topics) {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext()) {
            int i = 0;

            for (RatchetTopic topic : topics) {
                context.registerBean("topic" + i++, RatchetTopic.class, () -> topic);
            }

            context.registerBean(
                    RatchetAdmin.class,
                    () -> {
                        RatchetAdmin admin = new RatchetAdmin(client);
                        admin.setFailFast(true);
                        return admin;
                    });
            context.refresh();
        }
    }

    @Test
    void createsMissingTopicsAndNeverAltersExistingOnes() {
        startContext(
                RatchetTopic.of("it-orders", TopicOptions.builder().partitions(2).build()),
                RatchetTopic.of("it-plain"));
        RatchetAdmin admin = new RatchetAdmin(client);
        Map<String, TopicInfo> found = admin.describeTopics("it-orders", "it-missing", "it-plain");
        assertThat(found).containsOnlyKeys("it-orders", "it-plain");
        assertThat(found.get("it-orders").partitions()).isEqualTo(2);

        // A second start that asks for other settings leaves the topic as it is.
        startContext(RatchetTopic.of("it-orders", TopicOptions.builder().partitions(4).build()));
        assertThat(admin.describeTopics("it-orders").get("it-orders").partitions()).isEqualTo(2);
    }

    @Test
    void namesTheSettingsThatDiffer() {
        TopicInfo info =
                client.admin()
                        .topics()
                        .create("it-differs", TopicOptions.builder().partitions(2).build());
        assertThat(RatchetAdmin.differences(TopicOptions.defaults(), info)).isEmpty();
        assertThat(RatchetAdmin.differences(TopicOptions.builder().partitions(2).build(), info))
                .isEmpty();
        TopicOptions other =
                TopicOptions.builder()
                        .partitions(4)
                        .retention(Retention.of(Duration.ofMinutes(5)))
                        .encryption(Encryption.ON)
                        .extensions("rr_protobuf")
                        .build();
        assertThat(RatchetAdmin.differences(other, info))
                .hasSize(4)
                .anySatisfy(d -> assertThat(d).startsWith("partitions 2 (bean 4)"))
                .anySatisfy(d -> assertThat(d).startsWith("retention "))
                .anySatisfy(d -> assertThat(d).startsWith("encrypted false (bean ON)"))
                .anySatisfy(d -> assertThat(d).startsWith("extensions [] (bean [rr_protobuf])"));
    }
}
