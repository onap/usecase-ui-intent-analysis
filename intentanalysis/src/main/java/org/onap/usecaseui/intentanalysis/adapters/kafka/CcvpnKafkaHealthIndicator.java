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

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.event.ConsumerRetryAuthEvent;
import org.springframework.kafka.event.ConsumerRetryAuthSuccessfulEvent;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.event.KafkaEvent;
import org.springframework.kafka.listener.MessageListenerContainer;

class CcvpnKafkaHealthIndicator implements HealthIndicator {
    private final KafkaListenerEndpointRegistry registry;
    private final Set<Object> consumersRetryingAuth = ConcurrentHashMap.newKeySet();

    CcvpnKafkaHealthIndicator(KafkaListenerEndpointRegistry registry) {
        this.registry = registry;
    }

    @EventListener
    public void onAuthRetry(ConsumerRetryAuthEvent event) {
        if (isCcvpnEvent(event)) {
            consumersRetryingAuth.add(event.getSource());
        }
    }

    @EventListener({ConsumerRetryAuthSuccessfulEvent.class, ConsumerStoppedEvent.class})
    public void onAuthRetryEnded(KafkaEvent event) {
        if (isCcvpnEvent(event)) {
            consumersRetryingAuth.remove(event.getSource());
        }
    }

    @Override
    public Health health() {
        MessageListenerContainer listener = registry.getListenerContainer(CcvpnNotificationListener.LISTENER_ID);
        if (listener == null || !listener.isRunning()) {
            return Health.down().withDetail("reason", "CCVPN Kafka listener is stopped").build();
        }
        if (!consumersRetryingAuth.isEmpty()) {
            return Health.down().withDetail("reason", "Kafka authentication or authorization retry in progress")
                    .build();
        }
        return Health.up().build();
    }

    private boolean isCcvpnEvent(KafkaEvent event) {
        MessageListenerContainer container = event.getContainer(MessageListenerContainer.class);
        return CcvpnNotificationListener.LISTENER_ID.equals(container.getListenerId());
    }
}
