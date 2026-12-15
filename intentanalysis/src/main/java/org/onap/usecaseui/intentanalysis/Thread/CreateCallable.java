/*
 * Copyright (C) 2023 CMCC, Inc. and others. All rights reserved.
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
package org.onap.usecaseui.intentanalysis.Thread;

import lombok.extern.slf4j.Slf4j;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;
import org.onap.usecaseui.intentanalysis.bean.models.Intent;
import org.onap.usecaseui.intentanalysis.bean.models.IntentEventRecord;
import org.onap.usecaseui.intentanalysis.bean.models.IntentGoalBean;
import org.onap.usecaseui.intentanalysis.eventAndPublish.event.IntentCreateEvent;
import org.onap.usecaseui.intentanalysis.intentBaseService.IntentManagementFunction;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentEventRecord.IntentEventRecordService;
import org.onap.usecaseui.intentanalysis.intentBaseService.intentModule.ActuationModule;
import org.onap.usecaseui.intentanalysis.mapper.IntentMapper;
import org.onap.usecaseui.intentanalysis.service.IntentService;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
public class CreateCallable implements Callable<String> {
    private Intent originalIntent;
    private IntentGoalBean intentGoalBean;
    private IntentManagementFunction handler;
    private ApplicationContext applicationContext;

    public CreateCallable() {
    }
    public CreateCallable(Intent originalIntent, IntentGoalBean intentGoalBean, IntentManagementFunction handler, ApplicationContext applicationContext) {
        this.originalIntent = originalIntent;
        this.intentGoalBean = intentGoalBean;
        this.handler = handler;
        this.applicationContext = applicationContext;
    }

    @Override
    public String call() {
        CompletableFuture<Void> completion = intentGoalBean.getDeletionCompletion();
        try {
            return operate(completion);
        } catch (RuntimeException failure) {
            if (completion != null) {
                completion.completeExceptionally(failure);
            }
            throw failure;
        }
    }

    private String operate(CompletableFuture<Void> completion) {
        ActuationModule actuationModule = handler.getActuationModule();
        IntentGoalType type = intentGoalBean.getIntentGoalType();
        if (completion != null) {
            deleteAndRecord(actuationModule);
            completion.complete(null);
        } else {
            if (type == IntentGoalType.CREATE) {
                actuationModule.saveIntentToDb(intentGoalBean.getIntent());
            } else if (type == IntentGoalType.UPDATE) {
                actuationModule.updateIntentToDb(intentGoalBean.getIntent());
            } else if (type == IntentGoalType.DELETE) {
                actuationModule.deleteIntentToDb(intentGoalBean.getIntent());
            }
            actuationModule.fulfillIntent(intentGoalBean, handler);
            actuationModule.updateIntentOperationInfo(originalIntent, intentGoalBean);
            publishSuccess();
        }
        log.info("{} Intent operate finished", intentGoalBean.getIntent().getIntentName());
        return intentGoalBean.getIntent().getIntentName() + " Intent operate finished";
    }

    private void deleteAndRecord(ActuationModule actuationModule) {
        String childId = intentGoalBean.getIntent().getIntentId();
        TransactionTemplate transaction = new TransactionTemplate(
                applicationContext.getBean(PlatformTransactionManager.class));
        transaction.setTimeout(1 + (int) TimeUnit.NANOSECONDS.toSeconds(remainingDeletionTime() - 1));
        transaction.executeWithoutResult(status -> {
            // Serialize teardown across replicas and reload the child after obtaining the lock.
            if (applicationContext.getBean(IntentMapper.class).lockIntent(childId) == null) {
                boolean completed = applicationContext.getBean(IntentEventRecordService.class)
                        .getRecordByPid(originalIntent.getIntentId(), IntentGoalType.DELETE.name()).stream()
                        .anyMatch(record -> childId.equals(record.getIntentId())
                                && IntentEventRecord.CONFIRMED_DELETION.equals(record.getIntentStatus()));
                if (!completed) {
                    throw new IllegalStateException(
                            "Missing sub-intent without a successful deletion record: " + childId);
                }
                return;
            }
            remainingDeletionTime();
            intentGoalBean.setIntent(applicationContext.getBean(IntentService.class).getIntent(childId));
            actuationModule.fulfillIntent(intentGoalBean, handler);
            actuationModule.updateIntentOperationInfo(originalIntent, intentGoalBean);
            remainingDeletionTime();
            if (!intentGoalBean.isDeferLocalDeletion()) {
                actuationModule.deleteIntentToDb(intentGoalBean.getIntent());
                applicationContext.publishEvent(new IntentCreateEvent(this, originalIntent, intentGoalBean, handler,
                        IntentEventRecord.CONFIRMED_DELETION));
            }
        });
    }

    private long remainingDeletionTime() {
        long remaining = intentGoalBean.getDeletionDeadlineNanos() - System.nanoTime();
        if (remaining <= 0) {
            throw new IllegalStateException("Sub-intent deletion deadline expired");
        }
        return remaining;
    }

    private void publishSuccess() {
        applicationContext.publishEvent(new IntentCreateEvent(this, originalIntent, intentGoalBean, handler, "success"));
    }
}
