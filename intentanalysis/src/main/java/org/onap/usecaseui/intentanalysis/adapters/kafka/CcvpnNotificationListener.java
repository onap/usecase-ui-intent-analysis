/*
 * ============LICENSE_START=======================================================
 * ONAP - UUI
 * ================================================================================
 * Copyright 2023 Huawei Technologies Co., Ltd.
 * Modifications Copyright (C) 2026 Deutsche Telekom AG. All rights reserved.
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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.onap.usecaseui.intentanalysis.bean.enums.FulfillmentStatus;
import org.onap.usecaseui.intentanalysis.bean.enums.NotFulfilledState;
import org.onap.usecaseui.intentanalysis.bean.models.FulfillmentOperation;
import org.onap.usecaseui.intentanalysis.service.ComponentNotificationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "intent-analysis.kafka.enabled", havingValue = "true")
public class CcvpnNotificationListener {
    static final String LISTENER_ID = "ccvpn-notifications";

    private final ComponentNotificationService componentNotificationService;
    private final ObjectReader notificationReader;

    /**
     * Creates the Kafka adapter with a JSON reader scoped to CCVPN notifications.
     *
     * @param componentNotificationService service that persists the fulfillment outcome
     * @param objectMapper application JSON mapper
     */
    public CcvpnNotificationListener(ComponentNotificationService componentNotificationService,
            ObjectMapper objectMapper) {
        this.componentNotificationService = componentNotificationService;
        this.notificationReader = objectMapper.readerFor(NotificationEventModel.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * Processes one DCAE or Policy notification inside the consumer's offset lifecycle.
     *
     * @param record Kafka record containing a CCVPN notification
     */
    @KafkaListener(id = LISTENER_ID, idIsGroup = false, containerFactory = "ccvpnKafkaListenerContainerFactory",
        topics = {
            "${intent-analysis.kafka.dcae-topic}", "${intent-analysis.kafka.policy-topic}"
        })
    public void receive(ConsumerRecord<String, String> record) {
        NotificationEventEntity entity = readEntity(record.value());

        FulfillmentOperation operation = new FulfillmentOperation();
        operation.setOperation("Assurance");
        operation.setFulfillmentStatus(FulfillmentStatus.NOT_FULFILLED);
        operation.setObjectInstances(List.of(entity.getId()));
        operation.setNotFulfilledState(NotFulfilledState.FULFILMENTFAILED);
        operation.setNotFulfilledReason(entity.getReason());
        componentNotificationService.callBack(operation);
    }

    private NotificationEventEntity readEntity(String payload) {
        if (payload == null) {
            throw new InvalidNotificationException("CCVPN notification has no value");
        }

        try {
            JsonNode notification = notificationReader.readTree(payload);
            JsonNode id = notification.path("entity").path("id");
            if (!id.isTextual() || id.textValue().isBlank()) {
                throw new InvalidNotificationException("CCVPN notification must have a non-blank string entity.id");
            }

            NotificationEventModel event = notificationReader.readValue(payload);
            return event.getEntity();
        } catch (JsonProcessingException e) {
            throw new InvalidNotificationException("CCVPN notification contains invalid JSON", e);
        }
    }

    static class InvalidNotificationException extends RuntimeException {
        InvalidNotificationException(String message) {
            super(message);
        }

        InvalidNotificationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
