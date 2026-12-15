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

import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONPath;
import com.alibaba.fastjson2.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import org.apache.ibatis.io.Resources;
import org.onap.usecaseui.intentanalysis.adapters.policy.PolicyService;
import org.onap.usecaseui.intentanalysis.adapters.policy.apicall.PolicyAPICall;
import org.onap.usecaseui.intentanalysis.adapters.policy.apicall.PolicyAuthConfig;
import org.onap.usecaseui.intentanalysis.util.RestfulServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import retrofit2.Response;

@Service
public class PolicyServiceImpl implements PolicyService {

    private static final Logger logger = LoggerFactory.getLogger(PolicyServiceImpl.class);

    private PolicyAPICall policyAPICall;

    @Value("${rest.msb.base-url:}")
    private String msbBaseUrl;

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

    /** Updates the shared slice monitoring policy using the current version from Policy. */
    @Override
    public synchronized boolean updateIntentConfigPolicy(String cllId, String originalBW, String closedLoopStatus) {
        try {
            RequestBody typeBody = RequestBody.create(MediaType.parse("application/json"),
                    readPolicyTemplate("intent_configs_policy_type.json"));
            Response<ResponseBody> type = getPolicyAPICall().createPolicyType(typeBody).execute();
            logger.info("Create intent configuration policy type, code: {} body: {}", type.code(),
                    getResponseBodyStr(type));
            if (!type.isSuccessful()) {
                return false;
            }

            String policyName = IntentConfigPolicyConstants.policyName;
            String policyType = IntentConfigPolicyConstants.policyType;
            String policyTypeVersion = IntentConfigPolicyConstants.policyTypeVersion;
            Response<ResponseBody> current = getPolicyAPICall()
                    .getPolicy(policyType, policyTypeVersion, policyName, "latest").execute();
            String currentBody = getResponseBodyStr(current);
            String version = IntentConfigPolicyConstants.policyVersion;
            if (current.isSuccessful()) {
                Object latestVersion = JSONPath.extract(currentBody,
                        "$.topology_template.policies[0]['" + policyName + "'].version");
                if (!(latestVersion instanceof String previous) || !previous.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
                    logger.error("Invalid version in latest intent configuration policy: {}", latestVersion);
                    return false;
                }
                if (!undeployAndRemovePolicy(policyName, previous)) {
                    return false;
                }
                int patchStart = previous.lastIndexOf('.') + 1;
                version = previous.substring(0, patchStart)
                        + new BigInteger(previous.substring(patchStart)).add(BigInteger.ONE);
            } else if (current.code() != HTTP_NOT_FOUND) {
                logger.error("Read latest intent configuration policy failed, code: {} body: {}",
                        current.code(), currentBody);
                return false;
            }

            JSONObject policyBody = JSONObject.parseObject(readPolicyTemplate("intent_configs_policy.json"));
            JSONObject policy = policyBody.getJSONObject("topology_template").getJSONArray("policies")
                    .getJSONObject(0).getJSONObject(policyName);
            policy.put("version", version);
            policy.getJSONObject("metadata").put("policy-version", version);
            JSONObject properties = policy.getJSONObject("properties");
            properties.put("cllId", cllId);
            properties.put("originalBw", originalBW);
            properties.put("closedLoopStatus", closedLoopStatus);
            RequestBody policyReq = RequestBody.create(MediaType.parse("application/json"), policyBody.toString());
            Response<ResponseBody> created = getPolicyAPICall()
                    .createPolicy(policyType, policyTypeVersion, policyReq).execute();
            logger.info("Create intent configuration policy, code: {} body: {}", created.code(),
                    getResponseBodyStr(created));
            if (!created.isSuccessful()) {
                return false;
            }

            JSONObject deployment = JSONObject.parseObject(readPolicyTemplate("deploy_intent_configs.json"));
            deployment.getJSONArray("policies").getJSONObject(0).put("policy-version", version);
            RequestBody deployReq = RequestBody.create(MediaType.parse("application/json"), deployment.toString());
            Response<ResponseBody> deployed = getPolicyAPICall().deployPolicy(deployReq).execute();
            logger.info("Deploy intent configuration policy, code: {} body: {}", deployed.code(),
                    getResponseBodyStr(deployed));
            return deployed.isSuccessful();
        } catch (IOException | JSONException e) {
            logger.error("Exception in update intent configuration policy.", e);
            return false;
        }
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
            return response.isSuccessful() && undeployAndRemovePolicy(policyName, policyVersion);
        } catch (IOException e) {
            logger.error("Exception in undeploy and remove policy.", e);
            return false;
        }
    }

    private boolean undeployAndRemovePolicy(String policyName, String policyVersion) throws IOException {
        Response<ResponseBody> undeployed = getPolicyAPICall().undeployPolicy(policyName, policyVersion).execute();
        String body = getResponseBodyStr(undeployed);
        logger.info("Undeploy policy, code: {} body: {}", undeployed.code(), body);
        if (!undeployed.isSuccessful() && undeployed.code() != HTTP_NOT_FOUND
                && !isAlreadyUndeployed(undeployed.code(), body, policyName, policyVersion)) {
            return false;
        }
        Response<ResponseBody> removed = getPolicyAPICall().removePolicy(policyName, policyVersion).execute();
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
