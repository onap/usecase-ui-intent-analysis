/*
 * ============LICENSE_START=======================================================
 * ONAP - UUI
 * ================================================================================
 * Copyright (C) 2026 Deutsche Telekom AG. All rights reserved.
 * ================================================================================
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * ============LICENSE_END=========================================================
 */

package org.onap.usecaseui.intentanalysis.adapters.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.onap.usecaseui.intentanalysis.bean.enums.FulfillmentStatus;
import org.onap.usecaseui.intentanalysis.bean.enums.NotFulfilledState;
import org.onap.usecaseui.intentanalysis.bean.models.FulfillmentOperation;
import org.onap.usecaseui.intentanalysis.mapper.ObjectInstanceMapper;
import org.onap.usecaseui.intentanalysis.service.ComponentNotificationService;
import org.onap.usecaseui.intentanalysis.service.impl.ComponentNotificationServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;

@SpringBootTest(classes = CcvpnNotificationListenerTest.KafkaTestConfiguration.class, properties = {
    "intent-analysis.kafka.enabled=true",
    "intent-analysis.kafka.dcae-topic=" + CcvpnNotificationListenerTest.DCAE_TOPIC,
    "intent-analysis.kafka.policy-topic=" + CcvpnNotificationListenerTest.POLICY_TOPIC,
    "intent-analysis.kafka.dead-letter-topic=" + CcvpnNotificationListenerTest.DEAD_LETTER_TOPIC,
    "spring.kafka.consumer.group-id=" + CcvpnNotificationListenerTest.CONSUMER_GROUP,
    "spring.kafka.consumer.auto-offset-reset=earliest",
    "spring.kafka.listener.ack-mode=record",
    "spring.kafka.producer.properties[max.request.size]=2097152"
})
@EmbeddedKafka(kraft = true, partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers", topics = {
    CcvpnNotificationListenerTest.DCAE_TOPIC, CcvpnNotificationListenerTest.POLICY_TOPIC,
    CcvpnNotificationListenerTest.DEAD_LETTER_TOPIC
})
@DirtiesContext
class CcvpnNotificationListenerTest {
    static final String DCAE_TOPIC = "ccvpn-dcae-test";
    static final String POLICY_TOPIC = "ccvpn-policy-test";
    static final String DEAD_LETTER_TOPIC = "ccvpn-dlt-test";

    static final String CONSUMER_GROUP = "ccvpn-notification-test";

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @Autowired
    private AtomicBoolean rejectConsumerPolls;

    @Autowired
    private CcvpnKafkaHealthIndicator kafkaHealth;

    @MockBean
    private ComponentNotificationService componentNotificationService;

    @Test
    void consumesTheLegacyJsonContractFromBothTopics() throws Exception {
        kafkaTemplate.send(DCAE_TOPIC, "cll-1", """
                {
                  "source": "DCAE",
                  "timestamp": 1765800000,
                  "entity": {
                    "id": "cll-1",
                    "operation": "Assurance",
                    "result": false,
                    "reason": 1e3
                  }
                }
                """).get(10, TimeUnit.SECONDS);

        kafkaTemplate.send(POLICY_TOPIC, "cll-2", """
                {"entity":{"id":"cll-2"},"additionalField":"ignored"}
                """).get(10, TimeUnit.SECONDS);

        verify(componentNotificationService, timeout(10000))
                .callBack(argThat(operation -> matches(operation, "cll-1", "1e3")));
        verify(componentNotificationService, timeout(10000))
                .callBack(argThat(operation -> matches(operation, "cll-2", null)));
    }

    @Test
    void publishesAnInvalidNotificationToTheDeadLetterTopic() throws Exception {
        String payload = """
                {"entity":{"id":123,"reason":"IDs are strings"}}
                """;
        try (Consumer<String, String> consumer = deadLetterConsumer()) {
            kafkaTemplate.send(DCAE_TOPIC, "invalid", payload).get(10, TimeUnit.SECONDS);
            ConsumerRecord<String, String> deadLetter =
                    KafkaTestUtils.getSingleRecord(consumer, DEAD_LETTER_TOPIC, Duration.ofSeconds(15));
            assertThat(deadLetter.key()).isEqualTo("invalid");
            assertThat(deadLetter.value()).isEqualTo(payload);
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC)).isNotNull();
            verifyNoInteractions(componentNotificationService);
        }
    }

    @Test
    void retriesAMessageWhenItsFirstProcessingAttemptFails() throws Exception {
        doThrow(new IllegalStateException("Database unavailable"))
                .doNothing()
                .when(componentNotificationService)
                .callBack(argThat(operation -> matches(operation, "cll-3", "Retry this event")));

        kafkaTemplate.send(POLICY_TOPIC, "cll-3", """
                {"entity":{"id":"cll-3","reason":"Retry this event"}}
                """).get(10, TimeUnit.SECONDS);

        verify(componentNotificationService, timeout(10000).times(2))
                .callBack(argThat(operation -> matches(operation, "cll-3", "Retry this event")));
    }

    @Test
    void retriesAndDeadLettersANotificationWithoutAnExpectationMapping() throws Exception {
        String instanceId = "unmapped-cll";
        String payload = """
                {"entity":{"id":"unmapped-cll"}}
                """;
        ObjectInstanceMapper objectInstanceMapper = mock(ObjectInstanceMapper.class);
        when(objectInstanceMapper.getParentIdByInstance(instanceId)).thenReturn(List.of());
        ComponentNotificationService callback = new ComponentNotificationServiceImpl();
        ReflectionTestUtils.setField(callback, "objectInstanceMapper", objectInstanceMapper);
        doAnswer(invocation -> {
            callback.callBack(invocation.getArgument(0));
            return null;
        }).when(componentNotificationService)
                .callBack(argThat(operation -> matches(operation, instanceId, null)));

        try (Consumer<String, String> consumer = deadLetterConsumer()) {
            kafkaTemplate.send(DCAE_TOPIC, instanceId, payload).get(10, TimeUnit.SECONDS);
            ConsumerRecord<String, String> deadLetter =
                    KafkaTestUtils.getSingleRecord(consumer, DEAD_LETTER_TOPIC, Duration.ofSeconds(15));
            assertThat(deadLetter.key()).isEqualTo(instanceId);
            assertThat(deadLetter.value()).isEqualTo(payload);
            verify(objectInstanceMapper, times(3)).getParentIdByInstance(instanceId);
        }
    }

    @Test
    void leavesTheSourceOffsetUncommittedUntilDeadLetterPublicationSucceeds() throws Exception {
        String key = "retry-dead-letter";
        AtomicBoolean firstAttempt = new AtomicBoolean(true);
        CountDownLatch retryStarted = new CountDownLatch(1);
        CountDownLatch publishDeadLetter = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (firstAttempt.getAndSet(false)) {
                return CompletableFuture.failedFuture(new IllegalStateException("Dead-letter publish failed"));
            }
            retryStarted.countDown();
            if (!publishDeadLetter.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to resume dead-letter publication");
            }
            return invocation.callRealMethod();
        }).when(kafkaTemplate).send(argThat((ProducerRecord<Object, Object> record) ->
                record != null && DEAD_LETTER_TOPIC.equals(record.topic()) && key.equals(record.key())));

        try (AdminClient admin = AdminClient.create(
                Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString()));
                Consumer<String, String> consumer = deadLetterConsumer()) {
            long sourceOffset = kafkaTemplate.send(POLICY_TOPIC, key, "{}").get(10, TimeUnit.SECONDS)
                    .getRecordMetadata().offset();

            assertThat(retryStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(committedPolicyOffset(admin)).isLessThanOrEqualTo(sourceOffset);
            publishDeadLetter.countDown();

            ConsumerRecord<String, String> deadLetter =
                    KafkaTestUtils.getSingleRecord(consumer, DEAD_LETTER_TOPIC, Duration.ofSeconds(15));
            assertThat(deadLetter.key()).isEqualTo(key);
            assertThat(deadLetter.value()).isEqualTo("{}");

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            long committedOffset = committedPolicyOffset(admin);
            while (committedOffset <= sourceOffset && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(50);
                committedOffset = committedPolicyOffset(admin);
            }
            assertThat(committedOffset).isEqualTo(sourceOffset + 1);
        } finally {
            publishDeadLetter.countDown();
        }
    }

    @Test
    void recoversAndReportsHealthyWhenKafkaAccessReturns() throws Exception {
        rejectConsumerPolls.set(true);
        try {
            assertKafkaHealth(Status.DOWN);
            kafkaTemplate.send(DCAE_TOPIC, "acl-recovery", """
                    {"entity":{"id":"acl-recovery"}}
                    """).get(10, TimeUnit.SECONDS);
        } finally {
            rejectConsumerPolls.set(false);
        }
        verify(componentNotificationService, timeout(10000))
                .callBack(argThat(operation -> matches(operation, "acl-recovery", null)));
        assertKafkaHealth(Status.UP);
    }

    @Test
    void deadLettersANearLimitRecordAndProcessesTheNextRecord() throws Exception {
        try (AdminClient admin = AdminClient.create(
                Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString()));
                Consumer<String, String> consumer = deadLetterConsumer()) {
            ConfigResource deadLetterTopic = new ConfigResource(ConfigResource.Type.TOPIC, DEAD_LETTER_TOPIC);
            AlterConfigOp topicLimit = new AlterConfigOp(
                    new ConfigEntry(TopicConfig.MAX_MESSAGE_BYTES_CONFIG, "2097152"), AlterConfigOp.OpType.SET);
            admin.incrementalAlterConfigs(Map.of(deadLetterTopic, List.of(topicLimit))).all().get(10, TimeUnit.SECONDS);

            String payload = "x".repeat(1_048_314);
            ProducerRecord<Object, Object> record = new ProducerRecord<>(DCAE_TOPIC, 0, "near-limit", payload);
            record.headers().add("publisher-header", new byte[32]);
            kafkaTemplate.send(record).get(10, TimeUnit.SECONDS);
            kafkaTemplate.send(DCAE_TOPIC, 0, "after-near-limit", """
                    {"entity":{"id":"after-near-limit"}}
                    """).get(10, TimeUnit.SECONDS);

            ConsumerRecord<String, String> deadLetter =
                    KafkaTestUtils.getSingleRecord(consumer, DEAD_LETTER_TOPIC, Duration.ofSeconds(15));
            assertThat(deadLetter.key()).isEqualTo("near-limit");
            assertThat(deadLetter.value()).isEqualTo(payload);
            assertThat(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET)).isNotNull();
            assertThat(deadLetter.headers()).noneMatch(header -> header.key().equals("publisher-header")
                    || header.key().equals(KafkaHeaders.DLT_EXCEPTION_STACKTRACE));
            verify(componentNotificationService, timeout(10000))
                    .callBack(argThat(operation -> matches(operation, "after-near-limit", null)));
        }
    }

    private void assertKafkaHealth(Status expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Status actual = kafkaHealth.health().getStatus();
        while (!actual.equals(expected) && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(50);
            actual = kafkaHealth.health().getStatus();
        }
        assertThat(actual).isEqualTo(expected);
    }

    private long committedPolicyOffset(AdminClient admin) throws Exception {
        OffsetAndMetadata committed = KafkaTestUtils.getCurrentOffset(admin, CONSUMER_GROUP, POLICY_TOPIC, 0);
        return committed == null ? -1L : committed.offset();
    }

    private Consumer<String, String> deadLetterConsumer() {
        Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps("dlt-" + UUID.randomUUID(), "false", broker),
                new StringDeserializer(), new StringDeserializer()).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, true, DEAD_LETTER_TOPIC);
        consumer.position(new TopicPartition(DEAD_LETTER_TOPIC, 0));
        return consumer;
    }

    private static boolean matches(FulfillmentOperation operation, String entityId, String reason) {
        return operation != null && "Assurance".equals(operation.getOperation())
                && FulfillmentStatus.NOT_FULFILLED.equals(operation.getFulfillmentStatus())
                && NotFulfilledState.FULFILMENTFAILED.equals(operation.getNotFulfilledState())
                && List.of(entityId).equals(operation.getObjectInstances())
                && Objects.equals(reason, operation.getNotFulfilledReason());
    }

    @ImportAutoConfiguration({KafkaAutoConfiguration.class, JacksonAutoConfiguration.class})
    @Import({CcvpnNotificationListener.class, CcvpnKafkaConfiguration.class})
    static class KafkaTestConfiguration {

        @Bean
        AtomicBoolean rejectConsumerPolls() {
            return new AtomicBoolean();
        }

        @Bean
        DefaultKafkaConsumerFactory<Object, Object> kafkaConsumerFactory(KafkaProperties kafkaProperties,
                AtomicBoolean rejectConsumerPolls) {
            DefaultKafkaConsumerFactory<Object, Object> factory =
                    new DefaultKafkaConsumerFactory<>(kafkaProperties.buildConsumerProperties());
            factory.addPostProcessor(consumer -> {
                Consumer<Object, Object> consumerSpy = spy(consumer);
                doAnswer(invocation -> {
                    if (rejectConsumerPolls.get()) {
                        throw new TopicAuthorizationException(Set.of(DCAE_TOPIC));
                    }
                    return invocation.callRealMethod();
                }).when(consumerSpy).poll(any(Duration.class));
                return consumerSpy;
            });
            return factory;
        }

        @Bean
        KafkaTemplate<Object, Object> kafkaTemplate(ProducerFactory<Object, Object> producerFactory) {
            return spy(new KafkaTemplate<>(producerFactory));
        }
    }
}
