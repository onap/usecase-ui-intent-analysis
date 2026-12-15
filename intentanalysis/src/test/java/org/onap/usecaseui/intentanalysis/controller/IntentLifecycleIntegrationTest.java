/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.onap.usecaseui.intentanalysis.controller;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.onap.usecaseui.intentanalysis.IntentAnalysisApplication;
import org.onap.usecaseui.intentanalysis.formatintentinputMgt.FormatIntentInputManagementFunction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(classes = IntentAnalysisApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.ssl.enabled=false",
            "server.servlet.context-path=/api/usecaseui-intent-analysis/v1",
            "intent.delete.timeout-ms=10000",
            "management.tracing.enabled=false"
        })
@DirtiesContext
class IntentLifecycleIntegrationTest {
    private static final String NLP_PREDICTION = "/api/online/predict";
    private static final String SO_CREATE = "/api/usecaseui-server/v1/intent/createIntentInstance";
    private static final String LEGACY_SO_DELETE = "/api/usecaseui-server/v1/intent/deleteIntentInstance";
    private static final String SO_DELETE = LEGACY_SO_DELETE + "/confirmed";
    private static final String POLICY_TYPES = "/policy/api/v1/policytypes";
    private static final String POLICY_ID = "onap.dcae.slicems.config";
    private static final String POLICY_CREATE =
            POLICY_TYPES + "/onap.policies.monitoring.docker.slicems.app/versions/1.0.0/policies";
    private static final String POLICY_VERSIONS = POLICY_CREATE + "/" + POLICY_ID;
    private static final String POLICY_STATUS = "/policy/pap/v1/policies/deployed/" + POLICY_ID + "/";
    private static final String ASSURANCE_STATUS = "/api/v1/ccvpn/assurance/";
    private static final String POLICY_BODY = "$.topology_template.policies[0]['" + POLICY_ID + "']";
    private static final String POLICY_DEPLOY = "/policy/pap/v1/pdps/policies";
    private static final WireMockServer DOWNSTREAM =
            new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private FormatIntentInputManagementFunction formatIntents;

    @DynamicPropertySource
    static void downstreamEndpoints(DynamicPropertyRegistry properties) {
        DOWNSTREAM.start();
        properties.add("rest.msb.base-url", DOWNSTREAM::baseUrl);
        properties.add("rest.nlp.predict-url", () -> DOWNSTREAM.baseUrl() + NLP_PREDICTION);
        properties.add("rest.slice-analysis.base-url", DOWNSTREAM::baseUrl);
    }

    @AfterAll
    static void stopDownstream() {
        DOWNSTREAM.stop();
    }

    @BeforeEach
    void resetDownstream() {
        DOWNSTREAM.resetAll();
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(5_000);
        requests.setReadTimeout(30_000);
        http.getRestTemplate().setRequestFactory(requests);
    }

    @AfterEach
    void verifyAllDownstreamRequestsWereStubbed() {
        assertThat(DOWNSTREAM.findAllUnmatchedRequests()).isEmpty();
    }

    @Test
    void createsAndReadsAnIntentWithDeliveryAndAssurance() throws IOException {
        stubDeliveryAndAssurance();
        ObjectNode intent = intentRequest("http-create-intent");

        JsonNode created = successfulBody(http.postForEntity("/intents", intent, JsonNode.class));
        assertThat(created.path("intentId").asText()).isEqualTo("http-create-intent");
        assertThat(created.path("intentGenerateType").asText()).isEqualTo("USERINPUT");

        JsonNode persisted = successfulBody(http.getForEntity("/intents/http-create-intent", JsonNode.class));
        assertThat(persisted.path("intentName").asText()).isEqualTo("CLL http-create-intent");
        assertThat(persisted.path("intentExpectations").size()).isEqualTo(2);
        String instanceId = provisionedInstanceId();
        DOWNSTREAM.verify(3, postRequestedFor(urlPathEqualTo(NLP_PREDICTION)));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(SO_CREATE))
                .withRequestBody(matchingJsonPath("$.accessPointOne.name", equalTo("source-endpoint")))
                .withRequestBody(matchingJsonPath("$.accessPointOne.bandwidth", equalTo("1000")))
                .withRequestBody(matchingJsonPath("$.cloudPointName", equalTo("destination-endpoint"))));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".properties.cllId", equalTo("cll-" + instanceId))));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_DEPLOY)));
    }

    @Test
    void createsAndDeploysTheNextPolicyVersionForAnExistingPolicy() throws IOException {
        stubDeliveryAndAssurance();
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).willReturn(okJson("""
                {"topology_template":{"policies":[{"onap.dcae.slicems.config":{"version":"1.0.0"}}]}}
                """)));
        String existingPolicy = "/" + POLICY_ID + "/versions/1.0.0";
        String undeployPath = POLICY_DEPLOY + existingPolicy;
        String removePath = "/policy/api/v1/policies" + existingPolicy;
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(undeployPath)).willReturn(okJson("{}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(removePath)).willReturn(okJson("{}")));
        stubPolicyVersion("1.0.1");

        successfulBody(http.postForEntity("/intents", intentRequest("http-replace-policy"), JsonNode.class));

        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(undeployPath)));
        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(removePath)));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".version", equalTo("1.0.1"))));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_DEPLOY))
                .withRequestBody(matchingJsonPath("$.policies[0]['policy-version']", equalTo("1.0.1"))));
    }

    @Test
    void deletesADeliveryIntentAndItsSoInstance() throws IOException {
        stubDeliveryAndAssurance();
        ObjectNode intent = deliveryIntentRequest("http-delete-intent");
        successfulBody(http.postForEntity("/intents", intent, JsonNode.class));
        String instanceId = provisionedInstanceId();

        successfulBody(http.exchange("/intents/http-delete-intent", HttpMethod.DELETE, null, JsonNode.class));
        JsonNode deleted = successfulBody(http.getForEntity("/intents/http-delete-intent", JsonNode.class));
        assertThat(deleted.isNull()).isTrue();
        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE))
                .withQueryParam("instanceId", equalTo(instanceId)));
    }

    @Test
    void retriesCombinedDeletionAfterPolicyAndSoFailures() throws IOException {
        stubDeliveryAndAssurance();
        String intentPath = "/intents/http-retry-combined-delete";
        successfulBody(http.postForEntity("/intents", intentRequest("http-retry-combined-delete"), JsonNode.class));
        String instanceId = provisionedInstanceId();

        String scenario = "Policy availability during deletion";
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).inScenario(scenario).whenScenarioStateIs(STARTED)
                .willReturn(serverError()).willSetStateTo("Available"));
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).inScenario(scenario).whenScenarioStateIs("Available")
                .willReturn(okJson("""
                        {"topology_template":{"policies":[{"onap.dcae.slicems.config":{"version":"1.0.0"}}]}}
                        """)));
        String oldPolicy = "/" + POLICY_ID + "/versions/1.0.0";
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(POLICY_DEPLOY + oldPolicy)).willReturn(okJson("{}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo("/policy/api/v1/policies" + oldPolicy)).willReturn(okJson("{}")));
        stubPolicyVersion("1.0.1");
        stubAssuranceConfirmation(instanceId, "1.0.1");
        String soScenario = "SO availability during deletion";
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE)).inScenario(soScenario).whenScenarioStateIs(STARTED)
                .willReturn(okJson("{\"code\":500}")).willSetStateTo("Available"));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE)).inScenario(soScenario).whenScenarioStateIs("Available")
                .willReturn(okJson("{\"code\":200,\"data\":\"deleted\"}")));

        assertDeleteFailedAndIntentStillExists(intentPath);
        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
        assertDeleteFailedAndIntentStillExists(intentPath);
        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
        assertThat(jdbc.queryForObject("""
                select count(*) from intent i
                join expectation e on e.intent_id = i.intent_id
                join object_instance oi on oi.parent_id = e.expectation_id
                where e.expectation_type = 'ASSURANCE' and oi.object_instance = ?
                """, Integer.class, "cll-" + instanceId)).isPositive();
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).atPriority(1).willReturn(okJson("""
                {"topology_template":{"policies":[{"onap.dcae.slicems.config":{"version":"1.0.1",
                "properties":{"cllId":"cll-%s","originalBw":"1000","closedLoopStatus":"false"}}}]}}
                """.formatted(instanceId))));

        successfulBody(http.exchange(intentPath, HttpMethod.DELETE, null, JsonNode.class));
        DOWNSTREAM.verify(2, getRequestedFor(urlPathEqualTo(ASSURANCE_STATUS + "cll-" + instanceId)));
        assertThat(successfulBody(http.getForEntity(intentPath, JsonNode.class)).isNull()).isTrue();
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".properties.cllId", equalTo("cll-" + instanceId)))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".properties.closedLoopStatus", equalTo("false")))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".properties.originalBw", equalTo("1000"))));
        DOWNSTREAM.verify(2, deleteRequestedFor(urlPathEqualTo(SO_DELETE))
                .withQueryParam("instanceId", equalTo(instanceId)));
    }

    @Test
    void legacyAssuranceSuccessCannotAuthorizeDeliveryTeardown() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-legacy-assurance-success";
        String path = "/intents/" + id;
        successfulBody(http.postForEntity("/intents", intentRequest(id), JsonNode.class));
        String instanceId = provisionedInstanceId();
        String assuranceId = jdbc.queryForObject("""
                select e.intent_id
                from intent_event_record e join object_instance oi on oi.object_instance = ?
                join expectation x on x.expectation_id = oi.parent_id and x.intent_id = e.intent_id
                where e.intent_name = 'CLL Assurance Intent' and e.operate_type = 'CREATE'
                """, String.class, "cll-" + instanceId);
        String businessId = jdbc.queryForObject(
                "select parent_id from intent_event_record where intent_id = ? and operate_type = 'CREATE'",
                String.class, assuranceId);
        jdbc.update("delete from intent where intent_id = ?", assuranceId);
        jdbc.update("""
                insert into intent_event_record(intent_id, intent_name, intent_status, operate_type, parent_id)
                values (?, 'CLL Assurance Intent', 'success', 'DELETE', ?)
                """, assuranceId, businessId);
        DOWNSTREAM.stubFor(get(urlPathEqualTo(ASSURANCE_STATUS + "cll-" + instanceId))
                .willReturn(okJson("{\"closedLoopStatus\":true,\"originalBw\":1000}")));
        DOWNSTREAM.resetRequests();

        JsonNode response = http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody();

        assertThat(response.at("/result_header/result_message").asText()).contains("confirmed deletion record");
        assertThat(successfulBody(http.getForEntity(path, JsonNode.class)).path("intentId").asText()).isEqualTo(id);
        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
    }

    @Test
    void rejectsDeletionWithinTheDeadlineWhenAnotherTransactionHoldsTheIntentLock() throws Exception {
        stubDeliveryAndAssurance();
        String id = "http-locked-delete";
        String path = "/intents/" + id;
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        long originalTimeout = formatIntents.getDeleteTimeoutMillis();
        formatIntents.setDeleteTimeoutMillis(250);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement lock = connection.prepareStatement(
                        "select intent_id from intent where intent_id = ? for update")) {
            connection.setAutoCommit(false);
            lock.setString(1, id);
            try (var locked = lock.executeQuery()) {
                assertThat(locked.next()).isTrue();
                assertDeletionTimesOut(path);
            } finally {
                connection.rollback();
            }
        } finally {
            formatIntents.setDeleteTimeoutMillis(originalTimeout);
        }

        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
    }

    @Test
    void rejectsDeletionWithinTheDeadlineWhenTheConnectionPoolIsExhausted() throws Exception {
        stubDeliveryAndAssurance();
        String id = "http-pool-exhausted-delete";
        String path = "/intents/" + id;
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        long originalTimeout = formatIntents.getDeleteTimeoutMillis();
        formatIntents.setDeleteTimeoutMillis(250);
        List<Connection> connections = new ArrayList<>();
        try {
            for (int i = 0; i < dataSource.getMaximumPoolSize(); i++) {
                connections.add(dataSource.getConnection());
            }
            assertDeletionTimesOut(path);
        } finally {
            formatIntents.setDeleteTimeoutMillis(originalTimeout);
            for (Connection connection : connections) {
                connection.close();
            }
        }

        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
        assertThat(successfulBody(http.getForEntity(path, JsonNode.class)).path("intentId").asText()).isEqualTo(id);
        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
    }

    @Test
    void concurrentDeletesOfTheSameIntentConfirmTeardownOnce() throws Exception {
        stubDeliveryAndAssurance();
        String path = "/intents/http-concurrent-delete";
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest("http-concurrent-delete"), JsonNode.class));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE))
                .willReturn(okJson("{\"code\":200,\"data\":\"deleted\"}").withFixedDelay(1_000)));

        CompletableFuture<ResponseEntity<JsonNode>> first = CompletableFuture.supplyAsync(() ->
                http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE))));
        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
        successfulBody(first.get(5, TimeUnit.SECONDS));

        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));
    }

    private void assertDeletionTimesOut(String path) throws Exception {
        JsonNode response = CompletableFuture.supplyAsync(() ->
                http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody()).get(3, TimeUnit.SECONDS);
        assertThat(response.at("/result_header/result_message").asText()).contains("deletion deadline expired");
    }

    @Test
    void checksPapAndSliceAnalysisBeforeDeletingDelivery() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-confirm-assurance";
        successfulBody(http.postForEntity("/intents", intentRequest(id), JsonNode.class));
        String instanceId = provisionedInstanceId();
        String path = "/intents/" + id;
        // A legacy record may store an integer with leading zeros.
        jdbc.update("update condition set condition_value = ? where condition_name = ?", "01000", "cll-" + instanceId);
        stubAssuranceConfirmation(instanceId, "1.0.0");
        String pap = POLICY_STATUS + "1.0.0";
        DOWNSTREAM.stubFor(get(urlPathEqualTo(pap)).inScenario("pap").whenScenarioStateIs(STARTED)
                .willReturn(okJson("{\"success-count\":0,\"incomplete-count\":1}")).willSetStateTo("deployed"));
        String assurance = ASSURANCE_STATUS + "cll-" + instanceId;
        DOWNSTREAM.stubFor(get(urlPathEqualTo(assurance)).inScenario("slice").whenScenarioStateIs(STARTED)
                .willReturn(okJson("{\"closedLoopStatus\":true,\"originalBw\":1000}")).willSetStateTo("applied"));

        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
        DOWNSTREAM.verify(2, getRequestedFor(urlPathEqualTo(pap)));
        DOWNSTREAM.verify(2, getRequestedFor(urlPathEqualTo(assurance)));
        var ordered = DOWNSTREAM.getAllServeEvents();
        assertThat(ordered.get(0).getRequest().getUrl()).startsWith(SO_DELETE);
    }

    @Test
    void stagesAnotherPolicyVersionAfterPapReportsATerminalFailure() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-pap-failed";
        String path = "/intents/" + id;
        successfulBody(http.postForEntity("/intents", intentRequest(id), JsonNode.class));
        String instanceId = provisionedInstanceId();
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_STATUS + "1.0.0"))
                .willReturn(okJson("{\"failure-count\":1}")));

        JsonNode failed = http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(failed.at("/result_header/result_code").asInt()).isEqualTo(500);
        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(SO_DELETE)));

        String disabledVersion = """
                {"topology_template":{"policies":[{"onap.dcae.slicems.config":{"version":"1.0.0",
                "properties":{"cllId":"cll-%s","originalBw":"1000","closedLoopStatus":"false"}}}]}}
                """.formatted(instanceId);
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).willReturn(okJson(disabledVersion)));
        String versionedPolicy = "/" + POLICY_ID + "/versions/1.0.0";
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(POLICY_DEPLOY + versionedPolicy)).willReturn(okJson("{}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo("/policy/api/v1/policies" + versionedPolicy))
                .willReturn(okJson("{}")));
        stubPolicyVersion("1.0.1");
        stubAssuranceConfirmation(instanceId, "1.0.1");

        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".version", equalTo("1.0.1"))));
    }

    @Test
    void pollsTheSameSoAttemptUntilItCompletes() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-poll-so-attempt";
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE))
                .withQueryParam("attempt", absent())
                .willReturn(okJson("{\"code\":200,\"data\":{\"status\":\"pending\",\"attempt\":0}}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE))
                .withQueryParam("attempt", equalTo("0"))
                .willReturn(okJson("{\"code\":200,\"data\":\"deleted\"}")));

        successfulBody(http.exchange("/intents/" + id, HttpMethod.DELETE, null, JsonNode.class));
        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE)).withQueryParam("attempt", absent()));
        DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE)).withQueryParam("attempt", equalTo("0")));
    }

    @Test
    void doesNotCommitAChildDeletionWhenUuiExceedsTheDeadline() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-delete-deadline";
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        String path = "/intents/" + id;
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE))
                .willReturn(okJson("{\"code\":200,\"data\":\"deleted\"}").withFixedDelay(2300)));

        long originalTimeout = formatIntents.getDeleteTimeoutMillis();
        formatIntents.setDeleteTimeoutMillis(1000);
        try {
            JsonNode response = http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody();
            assertThat(response.at("/result_header/result_code").asInt()).isEqualTo(500);
            await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                    DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(SO_DELETE))));
            assertThat(jdbc.queryForObject(
                    "select count(*) from intent_event_record where intent_name = ? and operate_type = 'DELETE'",
                    Integer.class, "CLL Delivery " + id)).isZero();
        } finally {
            formatIntents.setDeleteTimeoutMillis(originalTimeout);
        }
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE))
                .willReturn(okJson("{\"code\":200,\"data\":\"already-absent\"}")));
        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
    }

    @Test
    void cannotTriggerLegacyDeletionOnAnOlderUuiServer() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-unconfirmed-so";
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE)).willReturn(notFound()));

        String path = "/intents/" + id;
        JsonNode response = http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(response.at("/result_header/result_code").asInt()).isEqualTo(500);
        DOWNSTREAM.verify(0, deleteRequestedFor(urlPathEqualTo(LEGACY_SO_DELETE)));
        assertThat(successfulBody(http.getForEntity(path, JsonNode.class)).path("intentId").asText()).isEqualTo(id);
    }

    @Test
    void retainsAssuranceBandwidthWhenAnUpdateRemovesDelivery() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-retain-original-bandwidth";
        String path = "/intents/" + id;
        ObjectNode updated = (ObjectNode) successfulBody(
                http.postForEntity("/intents", intentRequest(id), JsonNode.class));
        String instanceId = provisionedInstanceId();
        String bandwidthContextId = jdbc.queryForObject("""
                select c.context_id from context c
                join intent i on i.intent_id = c.parent_id
                join expectation e on e.intent_id = i.intent_id
                join object_instance oi on oi.parent_id = e.expectation_id
                where c.context_name = 'CLL original bandwidth' and oi.object_instance = ?
                """, String.class, "cll-" + instanceId);
        jdbc.update("delete from condition where parent_id = ?", bandwidthContextId);
        jdbc.update("delete from context where context_id = ?", bandwidthContextId);
        ((ArrayNode) updated.path("intentExpectations")).remove(0);
        successfulBody(http.exchange(path, HttpMethod.PUT, new HttpEntity<>(updated), JsonNode.class));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(LEGACY_SO_DELETE))));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("""
                        select count(*) from context c join condition b on c.context_id = b.parent_id
                        where c.context_name = 'CLL original bandwidth' and b.condition_name = ?
                        """, Integer.class, "cll-" + instanceId)).isEqualTo(1));
        stubAssuranceConfirmation(instanceId, "1.0.0");
        DOWNSTREAM.resetRequests();

        successfulBody(http.exchange(path, HttpMethod.DELETE, null, JsonNode.class));
        DOWNSTREAM.verify(1, postRequestedFor(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".properties.originalBw", equalTo("1000"))));
    }

    @Test
    void reportsAMissingBusinessIntentAndRetainsTheParent() throws IOException {
        stubDeliveryAndAssurance();
        String id = "http-missing-business-intent";
        String path = "/intents/" + id;
        successfulBody(http.postForEntity("/intents", deliveryIntentRequest(id), JsonNode.class));
        String businessId = jdbc.queryForObject("""
                select d.condition_value from condition d join context c on c.context_id = d.parent_id
                where c.context_name = 'subIntent info' and c.parent_id = ?
                """, String.class, id);
        jdbc.update("delete from intent where intent_id = ?", businessId);

        JsonNode failed = http.exchange(path, HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(failed.at("/result_header/result_message").asText()).contains("Missing business intent", id);
        assertThat(successfulBody(http.getForEntity(path, JsonNode.class)).path("intentId").asText()).isEqualTo(id);
    }

    private void assertDeleteFailedAndIntentStillExists(String intentPath) {
        ResponseEntity<JsonNode> failed = http.exchange(intentPath, HttpMethod.DELETE, null, JsonNode.class);
        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(failed.getBody().at("/result_header/result_code").asInt()).isEqualTo(500);
        assertThat(successfulBody(http.getForEntity(intentPath, JsonNode.class)).path("intentId").asText())
                .isEqualTo("http-retry-combined-delete");
    }

    @Test
    void updatesAnIntentByRemovingItsDeliveryExpectation() throws IOException {
        stubDeliveryAndAssurance();
        ObjectNode intent = deliveryIntentRequest("http-update-intent");
        JsonNode created = successfulBody(http.postForEntity("/intents", intent, JsonNode.class));
        ObjectNode update = ((ObjectNode) created).deepCopy();
        update.put("intentName", "Updated CLLBusiness intent");
        ((ArrayNode) update.path("intentExpectations")).remove(0);

        JsonNode updated = successfulBody(http.exchange(
                "/intents/http-update-intent", HttpMethod.PUT, new HttpEntity<>(update), JsonNode.class));
        assertThat(updated.path("intentName").asText()).isEqualTo("Updated CLLBusiness intent");
        assertThat(updated.path("intentExpectations").size()).isZero();
        String instanceId = provisionedInstanceId();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                DOWNSTREAM.verify(1, deleteRequestedFor(urlPathEqualTo(LEGACY_SO_DELETE))
                        .withQueryParam("instanceId", equalTo(instanceId))));
    }

    @Test
    void retrievesAnInstanceAndExportsItsReport() throws IOException {
        stubDeliveryAndAssurance();
        ObjectNode intent = deliveryIntentRequest("http-report-intent");
        intent.putObject("intentFulfillmentInfo")
                .put("fulfillmentStatus", "NOT_FULFILLED")
                .put("notFulfilledState", "COMPLIANT")
                .put("notFulfilledReason", "Waiting for delivery");
        successfulBody(http.postForEntity("/intents", intent, JsonNode.class));

        JsonNode report = successfulBody(http.getForEntity("/intentReport/http-report-intent", JsonNode.class));
        String reportId = report.path("intentReportId").asText();
        String reference = report.path("intentReference").asText();
        assertThat(reportId).isNotBlank();
        assertThat(reference).isNotBlank();
        JsonNode instance = successfulBody(http.getForEntity("/intent/instance/{id}", JsonNode.class, reference));
        assertThat(instance.path("intentId").asText()).isEqualTo("http-report-intent");
        assertThat(instance.path("intentReportIds").get(0).asText()).isEqualTo(reportId);

        String beforeStart = successfulBody(http.getForEntity("/intentReport/http-report-intent", JsonNode.class))
                .path("intentReportId").asText();
        String atEnd = successfulBody(http.getForEntity("/intentReport/http-report-intent", JsonNode.class))
                .path("intentReportId").asText();
        setReportTime(beforeStart, "2025-01-14 23:59:59");
        setReportTime(reportId, "2025-01-15 00:00:00");
        setReportTime(atEnd, "2025-01-16 00:00:00");

        ObjectNode range = json.createObjectNode()
                .put("intentId", "http-report-intent")
                .put("startDate", "2025-01-15 00:00:00")
                .put("endData", "2025-01-16 00:00:00");
        ResponseEntity<String> export = http.postForEntity("/intentReport/export", range, String.class);
        assertThat(export.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(export.getBody()).startsWith("intentReportId,intentReference,fulfillmentId,")
                .contains(reportId + "," + reference + ",http-report-intent,")
                .contains("Waiting for delivery")
                .doesNotContain(beforeStart, atEnd);
    }

    private void setReportTime(String reportId, String reportTime) {
        int updated = jdbc.update("""
                update intent_report
                set report_time = to_timestamp(?, 'yyyy-MM-dd HH24:mi:ss')
                where intent_report_id = ?
                """, reportTime, reportId);
        assertThat(updated).isEqualTo(1);
    }

    @Test
    void registersUpdatesAndRemovesAnIntentManagementFunction() {
        String registrations = "/intentFunctionManage";
        String id = "http-test-imf";
        ObjectNode registration = json.createObjectNode()
                .put("id", id)
                .put("description", "HTTP test function")
                .put("supportArea", "TEST")
                .put("supportInterfaces", "CREATE")
                .put("handleName", "testHttpFunction")
                .put("intentFunctionType", "EXTERNALFUNCTION");

        successfulBody(http.postForEntity(registrations, registration, JsonNode.class));
        assertThat(registrations().findValuesAsText("id")).contains(id);
        registration.put("description", "Updated HTTP test function");
        String registrationPath = registrations + "/" + id;
        successfulBody(http.exchange(registrationPath, HttpMethod.PUT, new HttpEntity<>(registration), JsonNode.class));
        assertThat(registrations().findValuesAsText("description")).contains("Updated HTTP test function");
        successfulBody(http.exchange(registrationPath, HttpMethod.DELETE, null, JsonNode.class));
        assertThat(registrations().findValuesAsText("id")).doesNotContain(id);
    }

    @Test
    void rejectsUnsupportedIntentWithoutCallingDownstream() throws IOException {
        ObjectNode intent = intentRequest("unsupported-http-intent");
        intent.put("intentName", "Unsupported intent");

        ResponseEntity<JsonNode> rejected = http.postForEntity("/intents", intent, JsonNode.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody().at("/result_header/result_code").asInt()).isEqualTo(10005);
        assertThat(DOWNSTREAM.getAllServeEvents()).isEmpty();
    }

    private void stubDeliveryAndAssurance() {
        DOWNSTREAM.stubFor(post(urlPathEqualTo(NLP_PREDICTION)).withRequestBody(containing("source"))
                .willReturn(okJson("{\"Value\":\"source-endpoint\"}")));
        DOWNSTREAM.stubFor(post(urlPathEqualTo(NLP_PREDICTION)).withRequestBody(containing("destination"))
                .willReturn(okJson("{\"Value\":\"destination-endpoint\"}")));
        DOWNSTREAM.stubFor(post(urlPathEqualTo(NLP_PREDICTION)).withRequestBody(containing("bandwidth"))
                .willReturn(okJson("{\"Value\":\"1000\"}")));
        DOWNSTREAM.stubFor(post(urlPathEqualTo(SO_CREATE)).willReturn(okJson("{}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(SO_DELETE)).willReturn(okJson("{\"code\":200,\"data\":\"deleted\"}")));
        DOWNSTREAM.stubFor(delete(urlPathEqualTo(LEGACY_SO_DELETE))
                .willReturn(okJson("{\"code\":200,\"data\":\"ok\"}")));
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_VERSIONS)).willReturn(notFound()));
        DOWNSTREAM.stubFor(post(urlPathEqualTo(POLICY_TYPES))
                .withRequestBody(matchingJsonPath(
                        "$.policy_types['onap.policies.monitoring.docker.slicems.app'].version", equalTo("1.0.0")))
                .willReturn(okJson("{}")));
        stubPolicyVersion("1.0.0");
    }

    private void stubPolicyVersion(String version) {
        DOWNSTREAM.stubFor(post(urlPathEqualTo(POLICY_CREATE))
                .withRequestBody(matchingJsonPath(
                        POLICY_BODY + ".type", equalTo("onap.policies.monitoring.docker.slicems.app")))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".type_version", equalTo("1.0.0")))
                .withRequestBody(matchingJsonPath(POLICY_BODY + ".version", equalTo(version)))
                .willReturn(okJson("{}")));
        DOWNSTREAM.stubFor(post(urlPathEqualTo(POLICY_DEPLOY))
                .withRequestBody(matchingJsonPath("$.policies[0]['policy-id']", equalTo(POLICY_ID)))
                .withRequestBody(matchingJsonPath("$.policies[0]['policy-version']", equalTo(version)))
                .willReturn(aResponse().withStatus(202)));
    }

    private void stubAssuranceConfirmation(String instanceId, String version) {
        DOWNSTREAM.stubFor(get(urlPathEqualTo(POLICY_STATUS + version))
                .willReturn(okJson("{\"success-count\":1,\"failure-count\":0,\"incomplete-count\":0}")));
        DOWNSTREAM.stubFor(get(urlPathEqualTo(ASSURANCE_STATUS + "cll-" + instanceId))
                .willReturn(okJson("{\"closedLoopStatus\":false,\"originalBw\":1000}")));
    }

    private ObjectNode intentRequest(String intentId) throws IOException {
        try (InputStream input = new ClassPathResource("intent.json").getInputStream()) {
            ObjectNode intent = (ObjectNode) json.readTree(input);
            intent.put("intentId", intentId);
            intent.put("intentName", "CLL " + intentId);
            ArrayNode expectations = (ArrayNode) intent.get("intentExpectations");
            // Report export is exercised separately from the periodic scheduling behavior.
            expectations.remove(2);
            expectations.forEach(expectation -> {
                prefixId((ObjectNode) expectation, "expectationId", intentId);
                expectation.path("expectationTargets").forEach(target -> {
                    prefixId((ObjectNode) target, "targetId", intentId);
                    target.path("targetConditions").forEach(condition ->
                            prefixId((ObjectNode) condition, "conditionId", intentId));
                });
            });
            return intent;
        }
    }

    private ObjectNode deliveryIntentRequest(String intentId) throws IOException {
        ObjectNode intent = intentRequest(intentId);
        intent.put("intentName", "CLL Delivery " + intentId);
        ((ArrayNode) intent.path("intentExpectations")).remove(1);
        return intent;
    }

    private JsonNode successfulBody(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.at("/result_header/result_code").asInt())
                .as("service result: %s", body)
                .isEqualTo(200);
        return body.path("result_body");
    }

    private static void prefixId(ObjectNode object, String field, String prefix) {
        object.put(field, prefix + "-" + object.path(field).asText());
    }

    private String provisionedInstanceId() throws IOException {
        var requests = DOWNSTREAM.findAll(postRequestedFor(urlPathEqualTo(SO_CREATE)));
        assertThat(requests).hasSize(1);
        String instanceId = json.readTree(requests.get(0).getBody()).path("instanceId").asText();
        assertThat(instanceId).isNotBlank();
        return instanceId;
    }

    private JsonNode registrations() {
        ResponseEntity<JsonNode> response = http.getForEntity("/intentFunctionManage", JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }
}
