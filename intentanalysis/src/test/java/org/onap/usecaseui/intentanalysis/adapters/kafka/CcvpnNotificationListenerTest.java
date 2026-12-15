/*
 * ============LICENSE_START=======================================================
 * ONAP - UUI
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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.onap.usecaseui.intentanalysis.bean.enums.FulfillmentStatus;
import org.onap.usecaseui.intentanalysis.bean.enums.NotFulfilledState;
import org.onap.usecaseui.intentanalysis.bean.models.FulfillmentOperation;
import org.onap.usecaseui.intentanalysis.mapper.ObjectInstanceMapper;
import org.onap.usecaseui.intentanalysis.service.ComponentNotificationService;
import org.onap.usecaseui.intentanalysis.service.impl.ComponentNotificationServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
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
    "spring.kafka.consumer.group-id=ccvpn-notification-test",
    "spring.kafka.consumer.auto-offset-reset=earliest",
    "spring.kafka.listener.ack-mode=record"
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

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @MockBean
    private ComponentNotificationService componentNotificationService;

    @Test
    void consumesTheLegacyJsonContractFromBothTopics() throws Exception {
        kafkaTemplate.send(DCAE_TOPIC, "cll-1", """
                {
                  "source": "DCAE",
                  "timestamp": "2026-12-15T10:00:00Z",
                  "entity": {
                    "id": "cll-1",
                    "operation": "Assurance",
                    "result": "Failed",
                    "reason": "Bandwidth assurance failed"
                  }
                }
                """).get(10, TimeUnit.SECONDS);

        kafkaTemplate.send(POLICY_TOPIC, "cll-2", """
                {"entity":{"id":"cll-2"},"additionalField":"ignored"}
                """).get(10, TimeUnit.SECONDS);

        verify(componentNotificationService, timeout(10000))
                .callBack(argThat(operation -> matches(operation, "cll-1", "Bandwidth assurance failed")));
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
    }
}
