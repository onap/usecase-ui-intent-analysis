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
package org.onap.usecaseui.intentanalysis.cllBusinessIntentMgt;

import jakarta.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import lombok.Data;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang.StringUtils;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;
import org.onap.usecaseui.intentanalysis.bean.models.Condition;
import org.onap.usecaseui.intentanalysis.bean.models.FulfillmentInfo;
import org.onap.usecaseui.intentanalysis.bean.models.Intent;
import org.onap.usecaseui.intentanalysis.bean.models.IntentEventRecord;
import org.onap.usecaseui.intentanalysis.bean.models.IntentGoalBean;
import org.onap.usecaseui.intentanalysis.cllassuranceIntentmgt.CLLAssuranceIntentManagementFunction;
import org.onap.usecaseui.intentanalysis.cllassuranceIntentmgt.cllassurancemodule.CLLAssuranceActuationModule;
import org.onap.usecaseui.intentanalysis.common.ResponseConsts;
import org.onap.usecaseui.intentanalysis.eventAndPublish.event.IntentCreateEvent;
import org.onap.usecaseui.intentanalysis.exception.CommonException;
import org.onap.usecaseui.intentanalysis.formatintentinputMgt.FormatIntentInputManagementFunction;
import org.onap.usecaseui.intentanalysis.intentBaseService.IntentManagementFunction;
import org.onap.usecaseui.intentanalysis.intentBaseService.contextService.IntentContextService;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentEventRecord.IntentEventRecordService;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.ActuationModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.DecisionModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.KnowledgeModule;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentinterfaceservice.IntentInterfaceService;
import org.onap.usecaseui.intentanalysis.service.ContextService;
import org.onap.usecaseui.intentanalysis.service.IntentService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Slf4j
@Data
@Component("CLLBusinessIntentManagementFunction")
public class CLLBusinessIntentManagementFunction extends IntentManagementFunction {

    private final ConcurrentMap<String, CompletableFuture<Void>> inFlightDeletions = new ConcurrentHashMap<>();

    @Resource(name = "CLLBusinessActuationModule")
    public void setActuationModule(ActuationModule actuationModule) {
        this.actuationModule = actuationModule;
    }

    @Resource(name = "CLLBusinessKnowledgeModule")
    public void setKnowledgeModule(KnowledgeModule knowledgeModule) {
        this.knowledgeModule = knowledgeModule;
    }

    @Resource(name = "CLLBusinessDecisionModule")
    public void setDecisionModule(DecisionModule decisionModule) {
        this.decisionModule = decisionModule;
    }

    @Autowired
    public IntentContextService intentContextService;
    @Autowired
    IntentInterfaceService intentInterfaceService;
    @Autowired
    ApplicationContext applicationContext;
    @Autowired
    ContextService contextService;
    @Autowired
    IntentService intentService;
    @Autowired
    IntentEventRecordService intentEventRecordService;

    @Value("${intent.delete.timeout-ms:300000}")
    private long deleteTimeoutMillis;

    @Autowired
    private FormatIntentInputManagementFunction formatIntentInputManagementFunction;

    @Resource(name = "intentTaskExecutor")
    ThreadPoolTaskExecutor executor;

    @Override
    public void receiveIntentAsOwner(IntentGoalBean intentGoalBean) {
        if (intentGoalBean.getIntentGoalType() == IntentGoalType.DELETE) {
            long deadline = intentGoalBean.getDeletionDeadlineNanos();
            if (deadline == 0) {
                deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deleteTimeoutMillis);
            }
            timeRemaining(intentGoalBean.getIntent().getIntentId(), deadline);
            deleteSubIntents(intentGoalBean, deadline);
        } else {
            IntentGoalBean originIntentGoalBean = detection(intentGoalBean);
            implementIntent(intentGoalBean.getIntent(), investigation(originIntentGoalBean));
        }
    }

    @Override
    public void receiveIntentAsHandler(Intent originalIntent, IntentGoalBean intentGoalBean, IntentManagementFunction handler) {
        ActuationModule actuationModule = handler.getActuationModule();
        IntentGoalType type = intentGoalBean.getIntentGoalType();
        handler.receiveIntentAsOwner(intentGoalBean);

        if (type == IntentGoalType.CREATE) {
            actuationModule.saveIntentToDb(intentGoalBean.getIntent());
        } else if (type == IntentGoalType.UPDATE) {
            actuationModule.updateIntentToDb(intentGoalBean.getIntent());
        } else if (type == IntentGoalType.DELETE) {
            actuationModule.deleteIntentToDb(intentGoalBean.getIntent());
        }
    }

    private void deleteSubIntents(IntentGoalBean goal, long deadline) {
        Intent intent = goal.getIntent();
        Map<IntentGoalBean, IntentManagementFunction> children = investigation(detection(goal));
        Set<String> pendingIds = intent.getIntentContexts().stream()
                .filter(context -> StringUtils.equals(context.getContextName(), "subIntent info"))
                .flatMap(context -> context.getContextConditions().stream())
                .map(Condition::getConditionValue)
                .collect(Collectors.toSet());

        children.keySet().forEach(child -> pendingIds.remove(child.getIntent().getIntentId()));
        checkPreviouslyDeletedChildren(intent.getIntentId(), pendingIds);

        // Assurance reads the delivery bandwidth to disable the policy.
        deleteChildren(intent, children, true, deadline);
        deleteChildren(intent, children, false, deadline);

        // Keep assurance available to recheck on retry until delivery teardown succeeds.
        for (Map.Entry<IntentGoalBean, IntentManagementFunction> child : children.entrySet()) {
            if (child.getValue() instanceof CLLAssuranceIntentManagementFunction) {
                timeRemaining(intent.getIntentId(), deadline);
                child.getValue().getActuationModule().deleteIntentToDb(child.getKey().getIntent());
                applicationContext.publishEvent(new IntentCreateEvent(this, intent, child.getKey(), child.getValue(),
                        IntentEventRecord.CONFIRMED_DELETION));
            }
        }
    }

    private void deleteChildren(Intent intent, Map<IntentGoalBean, IntentManagementFunction> children,
            boolean assurance, long deadline) {
        for (Map.Entry<IntentGoalBean, IntentManagementFunction> child : children.entrySet()) {
            if ((child.getValue() instanceof CLLAssuranceIntentManagementFunction) != assurance) {
                continue;
            }
            timeRemaining(intent.getIntentId(), deadline);
            IntentGoalBean childGoal = child.getKey();
            childGoal.setDeferLocalDeletion(assurance);
            String childId = childGoal.getIntent().getIntentId();
            CompletableFuture<Void> completion = startOrJoinDeletion(intent, childGoal, child.getValue(), deadline);
            try {
                completion.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                completion.cancel(true);
                Thread.currentThread().interrupt();
                throw interruptedDeletion(intent.getIntentId());
            } catch (TimeoutException e) {
                completion.cancel(true);
                throw timedOutDeletion(intent.getIntentId());
            } catch (ExecutionException e) {
                log.error("Sub-intent deletion failed for {}", childId, e.getCause());
                throw new CommonException("Could not delete sub-intent " + childId, ResponseConsts.RESPONSE_ERROR);
            }
        }
    }

    private CompletableFuture<Void> startOrJoinDeletion(Intent parent, IntentGoalBean child,
            IntentManagementFunction handler, long deadline) {
        String childId = child.getIntent().getIntentId();
        CompletableFuture<Void> completion = new CompletableFuture<>();
        CompletableFuture<Void> existing = inFlightDeletions.putIfAbsent(childId, completion);
        if (existing != null) {
            return existing;
        }
        completion.whenComplete((ignored, failure) -> inFlightDeletions.remove(childId, completion));
        child.setDeletionCompletion(completion);
        child.setDeletionDeadlineNanos(deadline);
        try {
            if (!intentInterfaceService.deleteInterface(parent, child, handler)) {
                completion.completeExceptionally(new IllegalStateException("Sub-intent rejected deletion: " + childId));
            }
        } catch (RuntimeException failure) {
            completion.completeExceptionally(failure);
        }
        return completion;
    }

    private void checkPreviouslyDeletedChildren(String parentId, Set<String> pendingIds) {
        if (pendingIds.isEmpty()) {
            return;
        }
        for (IntentEventRecord record : intentEventRecordService.getRecordByPid(
                parentId, IntentGoalType.DELETE.name())) {
            if (IntentEventRecord.CONFIRMED_DELETION.equals(record.getIntentStatus())) {
                pendingIds.remove(record.getIntentId());
            }
        }
        if (!pendingIds.isEmpty()) {
            throw new CommonException("Missing sub-intents without a confirmed deletion record for " + parentId
                    + ": " + pendingIds, ResponseConsts.RESPONSE_ERROR);
        }
    }

    private long timeRemaining(String intentId, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw timedOutDeletion(intentId);
        }
        return remaining;
    }

    private CommonException timedOutDeletion(String intentId) {
        return new CommonException("Timed out waiting for sub-intents of " + intentId + " to be deleted",
                ResponseConsts.RESPONSE_ERROR);
    }

    private CommonException interruptedDeletion(String intentId) {
        return new CommonException("Interrupted while waiting for sub-intents of " + intentId + " to be deleted",
                ResponseConsts.RESPONSE_ERROR);
    }

    @Override
    public void createReport(String intentId, FulfillmentInfo fulfillmentInfo) {
        String parentIntentId = intentService.findParentByIntentId(intentId);
        intentInterfaceService.reportInterface(formatIntentInputManagementFunction, parentIntentId, fulfillmentInfo);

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

    @SneakyThrows
    public boolean implementIntent(Intent originIntent, LinkedHashMap<IntentGoalBean, IntentManagementFunction> linkedIntentMap) {
        for (Map.Entry<IntentGoalBean, IntentManagementFunction> child : linkedIntentMap.entrySet()) {
            if (child.getKey().getIntentGoalType() == IntentGoalType.UPDATE
                    && child.getValue().getActuationModule() instanceof CLLAssuranceActuationModule assurance) {
                assurance.rememberBandwidth(child.getKey().getIntent());
            }
        }
        for (Map.Entry<IntentGoalBean, IntentManagementFunction> next : linkedIntentMap.entrySet()) {
            IntentGoalBean newIntentGoalBean = next.getKey();
            IntentGoalType intentGoalType = newIntentGoalBean.getIntentGoalType();
            IntentManagementFunction handler = next.getValue();
            if (intentGoalType == IntentGoalType.CREATE) {
                Intent newIdIntent = decisionModule.intentObjectDefine(originIntent, next.getKey().getIntent());
                intentContextService.updateIntentOwnerHandlerContext(newIdIntent, this, handler);
                intentContextService.updateParentIntentContext(originIntent, newIdIntent);
                intentContextService.updateChindIntentContext(originIntent, newIdIntent);
                // contextService.updateContextList(originIntent.getIntentContexts(), originIntent.getIntentId());
                //intent-Distribution-create
                boolean isAcceptCreate = intentInterfaceService.createInterface(originIntent,
                        new IntentGoalBean(newIdIntent, IntentGoalType.CREATE), handler);
                // TODO: 2023/3/27  isParallel status need deal before distribution
                boolean isParallel = false;
                if (!isParallel) {
                    //Block and regularly query whether the event is published
                    boolean isPublish = false;
                    int count = 1;
                    while (!isPublish) {
                        // Set the timeout to be 60min
                        if (count >= 3600) {
                            throw new CommonException("Timed out for implementing intent", 500);
                        }
                        log.debug("Try to get record of intent CREATE event from DB.");
                        IntentEventRecord record = intentEventRecordService.getIntentEventRecordByIntentId(
                                newIdIntent.getIntentId(), intentGoalType.toString());
                        if (record != null) {
                            isPublish = true;
                            log.debug("Successfully got Intent Event Record from DB.");
                        } else {
                            log.debug("Index " + count + ": None Intent Event Record been got. Will try again.");
                        }
                        count++;
                        Thread.sleep(1000);
                    }
                }
                // return isAcceptCreate;
            } else if (intentGoalType == IntentGoalType.UPDATE) {
                //define process  just send probe interface
                // intent-Distribution-update
                boolean isAcceptupdate = intentInterfaceService.updateInterface(originIntent,
                        next.getKey(), handler);
            } else {
                // actuationModule.deleteIntentToDb(next.getKey().getIntent());
                // intent-Distribution-delete
                boolean isAcceptDelete = intentInterfaceService.deleteInterface(originIntent,
                        next.getKey(), handler);
            }
        }
        return false;
    }

}
