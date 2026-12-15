/*
 * Copyright 2022 Huawei Technologies Co., Ltd.
 *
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

package org.onap.usecaseui.intentanalysis.adapters.policy.impl;

import static java.net.HttpURLConnection.HTTP_BAD_REQUEST;
import static java.net.HttpURLConnection.HTTP_NOT_FOUND;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONPath;
import com.alibaba.fastjson2.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import org.apache.ibatis.io.Resources;
import org.onap.usecaseui.intentanalysis.adapters.policy.PolicyService;
import org.onap.usecaseui.intentanalysis.adapters.policy.apicall.PolicyAPICall;
import org.onap.usecaseui.intentanalysis.adapters.policy.apicall.SliceAssuranceApi;
import org.onap.usecaseui.intentanalysis.adapters.policy.apicall.PolicyAuthConfig;
import org.onap.usecaseui.intentanalysis.util.RestfulServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import retrofit2.Call;
import retrofit2.Response;

@Service
public class PolicyServiceImpl implements PolicyService {

    private static final Logger logger = LoggerFactory.getLogger(PolicyServiceImpl.class);

    private final ReentrantLock policyUpdates = new ReentrantLock();

    private PolicyAPICall policyAPICall;

    @Value("${rest.msb.base-url:}")
    private String msbBaseUrl;

    @Value("${rest.slice-analysis.base-url:http://dcae-slice-analysis-ms:8080/}")
    private String sliceAnalysisUrl;

    private SliceAssuranceApi sliceAssuranceApi;

    @Autowired
    PolicyAuthConfig policyAuthConfig;

    public PolicyAPICall getPolicyAPICall() {
        if (null == policyAPICall) {
            this.policyAPICall = RestfulServices.create(PolicyAPICall.class, policyAuthConfig.getUserName(),
                    policyAuthConfig.getPassword(), msbBaseUrl);
        }
        return this.policyAPICall;
    }

    public void setPolicyAPICall(PolicyAPICall policyAPICall) {
        this.policyAPICall = policyAPICall;
    }

    @Override
    public boolean createAndDeployModifyCLLPolicy() {
        try {
            //Create policy
            String policyBody = readPolicyTemplate("modifycll.json");
            logger.info(String.format("Create policy, request body: %s", policyBody));
            RequestBody policyReq = RequestBody.create(MediaType.parse("application/json"), policyBody);
            Response<ResponseBody> policyResponse = getPolicyAPICall().createPolicy(ModifyCLLPolicyConstants.policyType,
                    ModifyCLLPolicyConstants.policyTypeVersion, policyReq).execute();
            logger.info(String.format("Create policy result, code: %d body: %s", policyResponse.code(),
                    getResponseBodyStr(policyResponse)));
            if (!policyResponse.isSuccessful()) {
                logger.error("Create modify cll policy failed.");
                return false;
            }

            //Deploy policy
            String deployPolicyBody = readPolicyTemplate("deploy_modifycll.json");
            logger.info(String.format("Deploy policy, request body: %s", deployPolicyBody));
            RequestBody deployPolicyReq = RequestBody.create(MediaType.parse("application/json"),
                    deployPolicyBody);
            Response<ResponseBody> deployPolicyResponse = getPolicyAPICall().deployPolicy(deployPolicyReq).execute();
            logger.info(String.format("Deploy policy result, code: %d body: %s", deployPolicyResponse.code(),
                    getResponseBodyStr(deployPolicyResponse)));
            if (!deployPolicyResponse.isSuccessful()) {
                logger.error("Deploy modify cll policy failed.");
                return false;
            }

        } catch (IOException e) {
            logger.error("Exception in create and deploy modify cll policy.", e);
            return false;
        }
        return true;
    }

    @Override
    public boolean undeployAndRemoveModifyCLLPolicy() {
        return undeployAndRemovePolicyIfExist(ModifyCLLPolicyConstants.policyType,
                ModifyCLLPolicyConstants.policyTypeVersion, ModifyCLLPolicyConstants.policyName,
                ModifyCLLPolicyConstants.policyVersion);
    }

    @Override
    public boolean updateIntentConfigPolicy(String cllId, String originalBW, String closedLoopStatus) {
        return replacePolicy(cllId, originalBW, closedLoopStatus, defaultDeadline(), false);
    }

    @Override
    public boolean disableIntentConfigPolicy(String cllId, String originalBW, long deadlineNanos) {
        return replacePolicy(cllId, originalBW, "false", deadlineNanos, true);
    }

    private boolean replacePolicy(String cllId, String bandwidth, String status, long deadline, boolean confirm) {
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || !policyUpdates.tryLock(remaining, TimeUnit.NANOSECONDS)) {
                return false;
            }
            try {
                return replacePolicyUnderLock(cllId, bandwidth, status, deadline, confirm);
            } finally {
                policyUpdates.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | JSONException e) {
            logger.error("Could not replace intent configuration policy", e);
            return false;
        }
    }

    private boolean replacePolicyUnderLock(String cllId, String bandwidth, String status, long deadline,
            boolean confirm) throws IOException, InterruptedException {
        RequestBody typeBody = jsonRequest(readPolicyTemplate("intent_configs_policy_type.json"));
        if (!succeeded(getPolicyAPICall().createPolicyType(typeBody), deadline, "Create policy type")) {
            return false;
        }
        String policyName = IntentConfigPolicyConstants.policyName;
        String policyType = IntentConfigPolicyConstants.policyType;
        String typeVersion = IntentConfigPolicyConstants.policyTypeVersion;
        NavigableMap<String, JSONObject> versions = readPolicyVersions(policyName, policyType, typeVersion, deadline);
        JSONObject latest = versions.isEmpty() ? new JSONObject() : versions.lastEntry().getValue();
        if (bandwidth == null) {
            bandwidth = versions.descendingMap().values().stream()
                    .filter(properties -> cllId.equals(properties.getString("cllId")))
                    .map(properties -> properties.getString("originalBw"))
                    .filter(Objects::nonNull)
                    .findFirst().orElse(null);
        }
        int originalBandwidth;
        try {
            originalBandwidth = Integer.parseInt(bandwidth);
            bandwidth = Integer.toString(originalBandwidth);
        } catch (NumberFormatException e) {
            logger.error("Invalid original bandwidth for CLL {}", cllId);
            return false;
        }

        String version;
        boolean samePolicy = cllId.equals(latest.getString("cllId")) && bandwidth.equals(latest.getString("originalBw"))
                && status.equals(latest.getString("closedLoopStatus"));
        if (confirm && samePolicy
                && deploymentStatus(policyName, versions.lastKey(), deadline) != Deployment.FAILED) {
            version = versions.lastKey();
        } else {
            version = versions.isEmpty() ? IntentConfigPolicyConstants.policyVersion : nextVersion(versions.lastKey());
            RequestBody replacement = buildReplacement(policyName, version, cllId, bandwidth, status);
            // Persist the new version before retiring any old version so a retry can always recover it.
            if (!succeeded(getPolicyAPICall().createPolicy(policyType, typeVersion, replacement), deadline,
                    "Create replacement policy")) {
                return false;
            }
        }

        for (String previous : versions.headMap(version, false).keySet()) {
            if (!undeployPolicy(policyName, previous, deadline)) {
                return false;
            }
        }

        JSONObject deployment = JSONObject.parseObject(readPolicyTemplate("deploy_intent_configs.json"));
        deployment.getJSONArray("policies").getJSONObject(0).put("policy-version", version);
        if (!succeeded(getPolicyAPICall().deployPolicy(
                jsonRequest(deployment.toString())), deadline, "Deploy policy")) {
            return false;
        }
        if (!confirm) {
            return true;
        }
        if (!awaitDeployment(policyName, version, deadline) || !awaitAssuranceDisabled(cllId, originalBandwidth, deadline)) {
            return false;
        }
        // Only retire superseded definitions after confirmation. Other CLLs may need their bandwidth.
        for (var previous : versions.headMap(version, false).entrySet()) {
            if (cllId.equals(previous.getValue().getString("cllId"))) {
                removePolicy(policyName, previous.getKey(), deadline);
            }
        }
        return true;
    }

    private NavigableMap<String, JSONObject> readPolicyVersions(String name, String type, String typeVersion,
            long deadline) throws IOException {
        Response<ResponseBody> response = RestfulServices.executeBefore(
                getPolicyAPICall().getPolicyVersions(type, typeVersion, name), deadline);
        String body = getResponseBodyStr(response);
        NavigableMap<String, JSONObject> versions = new TreeMap<>(PolicyServiceImpl::compareVersions);
        if (response.code() == HTTP_NOT_FOUND) {
            return versions;
        }
        if (!response.isSuccessful()) {
            throw new IOException("Could not read existing policy versions. HTTP " + response.code());
        }
        JSONObject template = JSONObject.parseObject(body);
        JSONArray policies = template.getJSONObject("topology_template").getJSONArray("policies");
        for (int index = 0; index < policies.size(); index++) {
            JSONObject policy = policies.getJSONObject(index).getJSONObject(name);
            String version = policy.getString("version");
            if (version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
                throw new IOException("Unexpected monitoring policy version: " + version);
            }
            JSONObject properties = policy.getJSONObject("properties");
            versions.put(version, properties == null ? new JSONObject() : properties);
        }
        return versions;
    }

    private static int compareVersions(String first, String second) {
        String[] left = first.split("\\.");
        String[] right = second.split("\\.");
        for (int index = 0; index < left.length; index++) {
            int order = new BigInteger(left[index]).compareTo(new BigInteger(right[index]));
            if (order != 0) {
                return order;
            }
        }
        return 0;
    }

    private static String nextVersion(String previous) {
        int patch = previous.lastIndexOf('.') + 1;
        return previous.substring(0, patch) + new BigInteger(previous.substring(patch)).add(BigInteger.ONE);
    }

    private static RequestBody buildReplacement(String name, String version, String cllId, String bandwidth,
            String status) throws IOException {
        JSONObject body = JSONObject.parseObject(readPolicyTemplate("intent_configs_policy.json"));
        JSONObject policy = body.getJSONObject("topology_template").getJSONArray("policies").getJSONObject(0)
                .getJSONObject(name);
        policy.put("version", version);
        policy.getJSONObject("metadata").put("policy-version", version);
        JSONObject properties = policy.getJSONObject("properties");
        properties.put("cllId", cllId);
        properties.put("originalBw", bandwidth);
        properties.put("closedLoopStatus", status);
        return jsonRequest(body.toString());
    }

    private enum Deployment {
        PENDING, APPLIED, FAILED
    }

    private boolean awaitDeployment(String name, String version, long deadline)
            throws IOException, InterruptedException {
        while (deadline - System.nanoTime() > 0) {
            Deployment deployment = deploymentStatus(name, version, deadline);
            if (deployment != Deployment.PENDING) {
                return deployment == Deployment.APPLIED;
            }
            pauseBeforePoll(deadline);
        }
        return false;
    }

    private Deployment deploymentStatus(String name, String version, long deadline) throws IOException {
        Response<ResponseBody> response = RestfulServices.executeBefore(
                getPolicyAPICall().getDeploymentStatus(name, version), deadline);
        String body = getResponseBodyStr(response);
        if (response.code() == HTTP_NOT_FOUND) {
            return Deployment.PENDING;
        }
        if (!response.isSuccessful()) {
            throw new IOException("Could not read Policy deployment status. HTTP " + response.code());
        }
        JSONObject counts = JSONObject.parseObject(body);
        if (counts.getIntValue("failure-count") > 0) {
            return Deployment.FAILED;
        }
        if (counts.getIntValue("success-count") > 0 && counts.getIntValue("incomplete-count") == 0) {
            return Deployment.APPLIED;
        }
        return Deployment.PENDING;
    }

    private boolean awaitAssuranceDisabled(String cllId, int bandwidth, long deadline)
            throws IOException, InterruptedException {
        if (sliceAssuranceApi == null) {
            sliceAssuranceApi = RestfulServices.create(sliceAnalysisUrl, SliceAssuranceApi.class);
        }
        while (deadline - System.nanoTime() > 0) {
            Response<ResponseBody> response = RestfulServices.executeBefore(
                    sliceAssuranceApi.getStatus(cllId), deadline);
            String body = getResponseBodyStr(response);
            if (response.isSuccessful()) {
                JSONObject applied = JSONObject.parseObject(body);
                BigDecimal appliedBandwidth = applied.getBigDecimal("originalBw");
                if (Boolean.FALSE.equals(applied.getBoolean("closedLoopStatus")) && appliedBandwidth != null
                        && appliedBandwidth.compareTo(BigDecimal.valueOf(bandwidth)) == 0) {
                    return true;
                }
            } else {
                logger.warn("Slice Analysis assurance status returned HTTP {} for CLL {}", response.code(), cllId);
                return false;
            }
            pauseBeforePoll(deadline);
        }
        return false;
    }

    private static void pauseBeforePoll(long deadline) throws InterruptedException {
        TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(100), deadline - System.nanoTime()));
    }

    private boolean succeeded(Call<ResponseBody> request, long deadline, String description) throws IOException {
        Response<ResponseBody> result = RestfulServices.executeBefore(request, deadline);
        logger.info("{} returned HTTP {}: {}", description, result.code(), getResponseBodyStr(result));
        return result.isSuccessful();
    }

    private static RequestBody jsonRequest(String body) {
        return RequestBody.create(MediaType.parse("application/json"), body);
    }

    private static long defaultDeadline() {
        return System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
    }

    private boolean undeployAndRemovePolicyIfExist(String policyType, String policyTypeVersion, String policyName,
                                                   String policyVersion) {
        try {
            Response<ResponseBody> response = getPolicyAPICall().getPolicy(policyType, policyTypeVersion, policyName,
                    policyVersion).execute();
            logger.info("Query policy, code: {} body: {}", response.code(), getResponseBodyStr(response));
            if (response.code() == HTTP_NOT_FOUND) {
                return true;
            }
            return response.isSuccessful() && undeployAndRemovePolicy(policyName, policyVersion, defaultDeadline());
        } catch (IOException e) {
            logger.error("Exception in undeploy and remove policy.", e);
            return false;
        }
    }

    private boolean undeployAndRemovePolicy(String policyName, String policyVersion, long deadline) throws IOException {
        return undeployPolicy(policyName, policyVersion, deadline) && removePolicy(policyName, policyVersion, deadline);
    }

    private boolean undeployPolicy(String policyName, String policyVersion, long deadline) throws IOException {
        Response<ResponseBody> undeployed = RestfulServices.executeBefore(
                getPolicyAPICall().undeployPolicy(policyName, policyVersion), deadline);
        String body = getResponseBodyStr(undeployed);
        logger.info("Undeploy policy, code: {} body: {}", undeployed.code(), body);
        return undeployed.isSuccessful() || undeployed.code() == HTTP_NOT_FOUND
                || isAlreadyUndeployed(undeployed.code(), body, policyName, policyVersion);
    }

    private boolean removePolicy(String policyName, String policyVersion, long deadline) throws IOException {
        Response<ResponseBody> removed = RestfulServices.executeBefore(
                getPolicyAPICall().removePolicy(policyName, policyVersion), deadline);
        logger.info("Remove policy, code: {} body: {}", removed.code(), getResponseBodyStr(removed));
        return removed.isSuccessful() || removed.code() == HTTP_NOT_FOUND;
    }

    private static boolean isAlreadyUndeployed(int status, String body, String policyName, String version) {
        if (status != HTTP_BAD_REQUEST || body == null) {
            return false;
        }
        try {
            String expected = "policy does not appear in any PDP group: " + policyName + " " + version;
            return expected.equals(JSONPath.extract(body, "$.errorDetails"));
        } catch (JSONException e) {
            return false;
        }
    }

    private static String readPolicyTemplate(String name) throws IOException {
        try (InputStream input = Resources.getResourceAsStream("intentPolicy/" + name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private String getResponseBodyStr(Response<ResponseBody> response) throws IOException {
        ResponseBody body = response.isSuccessful() ? response.body() : response.errorBody();
        return body == null ? null : body.string();
    }
}
