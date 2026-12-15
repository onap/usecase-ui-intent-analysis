<!--
============LICENSE_START===================================================
ONAP - UUI
============================================================================
Copyright (C) 2022 Huawei Technologies Co., Ltd. All rights reserved.
============================================================================
Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
============LICENSE_END=====================================================
-->

# Intent Analysis Server

This source repository contains the ONAP UUI intent ayalysis server code.

## CCVPN notifications over Kafka

Intent Analysis consumes the same JSON notification from the DCAE and Policy
Kafka topics. Each Kafka record value contains one UTF-8 JSON object.

```json
{
  "source": "DCAE",
  "timestamp": "2026-12-15T10:00:00Z",
  "entity": {
    "id": "cll-service-instance-id",
    "operation": "Assurance",
    "result": "Failed",
    "reason": "Bandwidth assurance failed"
  }
}
```

`entity.id` is required and must be a non-blank CLL service instance ID.
`entity.reason` is optional. The service uses these fields to record an Assurance
fulfillment failure. `source`, `timestamp`, `entity.operation`, and `entity.result`
are optional string fields from the original notification model. For compatibility
with the Message Router consumer, optional string fields also accept numbers and
booleans, which are read as strings. Additional fields are allowed.

Kafka consumption is disabled by default. Set `KAFKA_NOTIFICATIONS_ENABLED=true`
and supply `SPRING_KAFKA_BOOTSTRAP_SERVERS` and the Spring Kafka security
properties for the broker. For ONAP Strimzi, use the authentication settings
and credentials from the deployment's Kafka listener and KafkaUser Secret.
The ONAP OOM Intent Analysis chart enables consumption and provisions the Kafka
topics, user, and permissions. Apply that chart configuration before rolling
out the Kafka-capable image.

| Environment variable | Default |
| --- | --- |
| `KAFKA_DCAE_TOPIC` | `unauthenticated.CCVPN_CL_DCAE_EVENT` |
| `KAFKA_POLICY_TOPIC` | `unauthenticated.CCVPN_CL_POLICY_EVENT` |
| `KAFKA_DEAD_LETTER_TOPIC` | `uui-intent-analysis-ccvpn-dlt` |
| `SPRING_KAFKA_CONSUMER_GROUP_ID` | `uui-intent-analysis` |

Provision the three topics before enabling consumption. Grant the service
read access to the two input topics and the consumer group, and write access to
the dead-letter topic. All replicas use the same group. A new group reads
retained records from the beginning by default. Override
`SPRING_KAFKA_CONSUMER_AUTO_OFFSET_RESET` if the deployment requires a
different starting position.

The listener commits offsets after processing or successful dead-letter
publication. Invalid notifications go to the dead-letter topic immediately.
Processing errors, including a missing intent mapping, get two retries before
dead-letter publication. Kafka can redeliver a record after a restart, for
example if the database committed before the Kafka offset was saved.
