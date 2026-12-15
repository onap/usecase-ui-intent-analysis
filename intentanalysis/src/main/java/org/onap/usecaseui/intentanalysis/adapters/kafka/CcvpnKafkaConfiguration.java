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

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "intent-analysis.kafka.enabled", havingValue = "true")
class CcvpnKafkaConfiguration {

    @Bean
    DefaultErrorHandler ccvpnKafkaErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate,
            @Value("${intent-analysis.kafka.dead-letter-topic}") String deadLetterTopic,
            @Value("${intent-analysis.kafka.dcae-topic}") String dcaeTopic,
            @Value("${intent-analysis.kafka.policy-topic}") String policyTopic) {
        if (deadLetterTopic.equals(dcaeTopic) || deadLetterTopic.equals(policyTopic)) {
            throw new IllegalArgumentException("The CCVPN dead-letter topic must differ from the source topics");
        }

        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, exception) -> new TopicPartition(deadLetterTopic, -1));
        recoverer.setFailIfSendResultIsError(true);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
        errorHandler.addNotRetryableExceptions(CcvpnNotificationListener.InvalidNotificationException.class);
        return errorHandler;
    }
}
