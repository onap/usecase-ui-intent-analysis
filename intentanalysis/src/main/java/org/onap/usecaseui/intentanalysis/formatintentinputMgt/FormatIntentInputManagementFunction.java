/*
 * Copyright (C) 2022 CMCC, Inc. and others. All rights reserved.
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
package org.onap.usecaseui.intentanalysis.formatintentinputMgt;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGenerateType;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;
import org.onap.usecaseui.intentanalysis.bean.models.Expectation;
import org.onap.usecaseui.intentanalysis.bean.models.FulfillmentInfo;
import org.onap.usecaseui.intentanalysis.bean.models.Intent;
import org.onap.usecaseui.intentanalysis.bean.models.IntentGoalBean;
import org.onap.usecaseui.intentanalysis.common.ResponseConsts;
import org.onap.usecaseui.intentanalysis.exception.CommonException;
import org.onap.usecaseui.intentanalysis.intentBaseService.IntentManagementFunction;
import org.onap.usecaseui.intentanalysis.intentBaseService.contextService.IntentContextService;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.ActuationModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.DecisionModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.KnowledgeModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentinterfaceservice.IntentInterfaceService;
import org.onap.usecaseui.intentanalysis.service.IntentDeletionTransaction;
import org.onap.usecaseui.intentanalysis.service.IntentService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Slf4j
@Data
@Component("formatIntentInputManagementFunction")
public class FormatIntentInputManagementFunction extends IntentManagementFunction {
    @Autowired
    public IntentContextService intentContextService;

    @Resource(name = "formatIntentInputKnowledgeModule")
    public void setKnowledgeModule(KnowledgeModule knowledgeModule) {
        this.knowledgeModule = knowledgeModule;
    }

    @Resource(name = "formatIntentInputActuationModule")
    public void setActuationModule(ActuationModule actuationModule) {

        this.actuationModule = actuationModule;
    }

    @Resource(name = "formatIntentInputDecisionModule")
    public void setDecisionModule(DecisionModule decisionModule) {

        this.decisionModule = decisionModule;
    }

    @Autowired
    IntentInterfaceService intentInterfaceService;
    @Autowired
    IntentService intentService;

    @Autowired
    private IntentDeletionTransaction deletionTransaction;

    @Resource(name = "intentDeletionExecutor")
    private ThreadPoolTaskExecutor deletionExecutor;

    @Value("${intent.delete.timeout-ms:300000}")
    private long deleteTimeoutMillis;

    public void deleteIntentById(String intentId) {
        long budget = TimeUnit.MILLISECONDS.toNanos(deleteTimeoutMillis);
        if (budget <= 0) {
            throw new CommonException("Intent deletion deadline expired", ResponseConsts.RESPONSE_ERROR);
        }
        long deadline = System.nanoTime() + budget;
        // Bound the request even while JDBC is waiting for a connection or finishing a statement.
        Future<?> deletion = deletionExecutor.submit(() -> deletionTransaction.execute(intentId, deadline, exists -> {
            if (exists) {
                Intent intent = intentService.getIntent(intentId);
                IntentGoalBean goal = new IntentGoalBean(intent, IntentGoalType.DELETE);
                goal.setDeletionDeadlineNanos(deadline);
                receiveIntentAsOwner(goal);
            }
        }));
        try {
            deletion.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            deletion.cancel(true);
            throw IntentDeletionTransaction.timedOut(intentId);
        } catch (InterruptedException e) {
            deletion.cancel(true);
            Thread.currentThread().interrupt();
            throw new CommonException("Interrupted while deleting intent " + intentId, ResponseConsts.RESPONSE_ERROR);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IllegalStateException("Could not delete intent " + intentId, e.getCause());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void receiveIntentAsOwner(IntentGoalBean intentGoalBean) {

        IntentGoalBean originIntentGoalBean = detection(intentGoalBean);
        LinkedHashMap<IntentGoalBean, IntentManagementFunction> linkedMap = investigation(originIntentGoalBean);
        implementIntent(intentGoalBean.getIntent(), linkedMap, intentGoalBean.getDeletionDeadlineNanos());
        generationIntentReport(intentGoalBean);
    }

    @Override
    public void receiveIntentAsHandler(Intent originalIntent, IntentGoalBean intentGoalBean, IntentManagementFunction handler) {
    }

    @Override
    public void createReport(String intentId, FulfillmentInfo fulfillmentInfo) {
        saveFulfillmentAndObjectInstance(intentId, fulfillmentInfo);
    }

    public IntentGoalBean detection(IntentGoalBean intentGoalBean) {
        Intent originIntent = intentGoalBean.getIntent();
        IntentGoalType intentGoalType = intentGoalBean.getIntentGoalType();
        if (intentGoalType == IntentGoalType.CREATE) {
            return knowledgeModule.intentCognition(originIntent);
        } else if (intentGoalType == IntentGoalType.UPDATE) {
            return new IntentGoalBean(intentGoalBean.getIntent(), IntentGoalType.UPDATE);
        } else {
            return new IntentGoalBean(intentGoalBean.getIntent(), IntentGoalType.DELETE);
        }
    }

    public LinkedHashMap<IntentGoalBean, IntentManagementFunction> investigation(IntentGoalBean intentGoalBean) {
        IntentGoalType intentGoalType = intentGoalBean.getIntentGoalType();
        if (intentGoalType == IntentGoalType.CREATE) {
            return decisionModule.investigationCreateProcess(intentGoalBean);
        } else if (intentGoalType == IntentGoalType.UPDATE) {
            return decisionModule.investigationUpdateProcess(intentGoalBean);
        } else {
            return decisionModule.investigationDeleteProcess(intentGoalBean);
        }
    }

    public boolean implementIntent(Intent originIntent, LinkedHashMap<IntentGoalBean, IntentManagementFunction> linkedIntentMap) {
        return implementIntent(originIntent, linkedIntentMap, 0);
    }

    private boolean implementIntent(Intent originIntent,
            LinkedHashMap<IntentGoalBean, IntentManagementFunction> linkedIntentMap, long deadline) {
        for (Map.Entry<IntentGoalBean, IntentManagementFunction> next : linkedIntentMap.entrySet()) {
            IntentGoalBean newIntentGoalBean = next.getKey();
            IntentGoalType intentGoalType = newIntentGoalBean.getIntentGoalType();
            if (intentGoalType == IntentGoalType.CREATE) {
                Intent newIdIntent = decisionModule.intentObjectDefine(originIntent, next.getKey().getIntent());
                intentContextService.updateIntentOwnerHandlerContext(newIdIntent, this, next.getValue());
                intentContextService.updateParentIntentContext(originIntent, newIdIntent);
                intentContextService.updateChindIntentContext(originIntent, newIdIntent);
                //intent-Distribution-create
                boolean isAcceptCreate = intentInterfaceService.createInterface(originIntent,
                        new IntentGoalBean(newIdIntent, IntentGoalType.CREATE), next.getValue());
                originIntent.setIntentGenerateType(IntentGenerateType.USERINPUT);
                //save user input intent
                actuationModule.saveIntentToDb(originIntent);
                return isAcceptCreate;
            } else if (intentGoalType == IntentGoalType.UPDATE) {
                log.info("formatIntentInputIMF UPDATE");
                //update cllBusinessIntent's expectation
                Intent subIntent = newIntentGoalBean.getIntent();
                updateIntentInfo(originIntent, subIntent);
                //update userInput intent
                actuationModule.updateIntentToDb(originIntent);
                // intent-Distribution and operate  |update cllBusiness intent
                boolean isAcceptUpdate = intentInterfaceService.updateInterface(originIntent,
                        new IntentGoalBean(subIntent, IntentGoalType.UPDATE), next.getValue());
            } else {
                //deal with userInput intent
                if (deadline != 0) {
                    IntentDeletionTransaction.remainingTime(originIntent.getIntentId(), deadline);
                }
                actuationModule.deleteIntentToDb(originIntent);
                // intent-Distribution-delete
                newIntentGoalBean.setDeletionDeadlineNanos(deadline);
                boolean accepted = intentInterfaceService.deleteInterface(
                        originIntent, newIntentGoalBean, next.getValue());
                if (!accepted && deadline != 0) {
                    throw new CommonException("Business intent rejected deletion for " + originIntent.getIntentId(),
                            ResponseConsts.RESPONSE_ERROR);
                }
            }
        }
        return true;
    }

    public void updateIntentInfo(Intent originIntent, Intent intent) {

        List<Expectation> originIntentExpectationList = originIntent.getIntentExpectations();
        List<Expectation> intentExpectationList = intent.getIntentExpectations();
        int newIntentExpectationNum = originIntentExpectationList.size();
        int oldIntentExpectationNum = intentExpectationList.size();

        List<Expectation> changeList = new ArrayList<>();
        if (newIntentExpectationNum != oldIntentExpectationNum) {
            if (newIntentExpectationNum < oldIntentExpectationNum) {

                for (Expectation oldExpectation : intentExpectationList) {//search
                    boolean bFindExpectation = false;
                    for (Expectation newExpectation : originIntentExpectationList) {//param
                        if (oldExpectation.getExpectationName().equals(newExpectation.getExpectationName())) {
                            bFindExpectation = true;
                            break;
                        }
                    }
                    if (bFindExpectation) {
                        changeList.add(oldExpectation);
                    }
                }
            }
        }
        intent.setIntentExpectations(changeList);
    }
}
