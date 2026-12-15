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

This source repository contains the ONAP UUI Intent Analysis server.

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
| `KAFKA_DLT_MAX_REQUEST_SIZE` | `2097152` bytes |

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

### Rolling over from Message Router

Configure the DCAE and Policy publishers to use the target Kafka cluster.
Send a test notification from each publisher and verify that it reaches the
configured topic and updates the intended CLL in Intent Analysis.

Before removing the old consumers, drain the Message Router subscriptions or
bridge their outstanding records into the Kafka topics. Message Router offsets
do not transfer to the Kafka consumer group. Choose the group's starting
position before cutover. Keep `earliest` for a new group that must process the
retained backlog. If only new events should be processed, start and verify the
group with `latest` before switching publishers.

Keep the dead-letter topic's `max.message.bytes` and the application's
`KAFKA_DLT_MAX_REQUEST_SIZE` above the largest uncompressed input record,
including its key and the recovery headers. The OOM defaults leave headroom
above the standard 1 MiB Kafka producer limit. If publishers use a higher limit,
raise both dead-letter limits accordingly. Dead-letter records preserve the key
and value, source topic, partition and offset, and exception class names.

When Kafka consumption is enabled, the `ccvpnKafka` Actuator health component
reports a stopped listener or an authentication or authorization retry.
The listener retries automatically when broker access is temporarily denied.

## CCVPN intent deletion

Deploy the UUI Server `/intent/deleteIntentInstance/confirmed` endpoint
and the Slice Analysis `/api/v1/ccvpn/assurance/{cllId}` endpoint first.
An explicit DELETE retains the intent when SO cannot confirm teardown
or Slice Analysis cannot confirm that assurance is disabled.
If a previous release removed a referenced child without confirmed teardown,
DELETE retains the parent for reconciliation with the downstream services.

Set `rest.slice-analysis.base-url` to the Slice Analysis service URL
with a trailing slash. The default is `http://dcae-slice-analysis-ms:8080/`.
Set `intent.delete.timeout-ms` to configure the explicit DELETE deadline.
The default is 300000 milliseconds.
