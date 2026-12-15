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

package org.onap.usecaseui.intentanalysis.service;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.onap.usecaseui.intentanalysis.common.ResponseConsts;
import org.onap.usecaseui.intentanalysis.exception.CommonException;
import org.onap.usecaseui.intentanalysis.mapper.IntentMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class IntentDeletionTransaction {
    private static final long LOCK_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

    private final PlatformTransactionManager transactionManager;
    private final IntentMapper intentMapper;

    public IntentDeletionTransaction(PlatformTransactionManager transactionManager, IntentMapper intentMapper) {
        this.transactionManager = transactionManager;
        this.intentMapper = intentMapper;
    }

    /**
     * Locks the intent row and executes the deletion work in the same transaction.
     */
    public void execute(String intentId, long deadline, Consumer<Boolean> delete) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        do {
            long remaining = remainingTime(intentId, deadline);
            long timeoutSeconds = 1 + TimeUnit.NANOSECONDS.toSeconds(remaining - 1);
            transaction.setTimeout((int) Math.min(timeoutSeconds, Integer.MAX_VALUE));
            if (Boolean.TRUE.equals(transaction.execute(status -> {
                remainingTime(intentId, deadline);
                String lockedId = intentMapper.tryLockIntent(intentId);
                if (lockedId == null && intentMapper.selectIntent(intentId) != null) {
                    // A plain read still sees the row skipped because another transaction holds it.
                    return false;
                }
                remainingTime(intentId, deadline);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        remainingTime(intentId, deadline);
                    }
                });
                delete.accept(lockedId != null);
                return true;
            }))) {
                return;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(LOCK_RETRY_NANOS, remainingTime(intentId, deadline)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw timedOut(intentId);
            }
        } while (true);
    }

    /**
     * Returns the remaining deletion budget in nanoseconds, or rejects expired work.
     */
    public static long remainingTime(String intentId, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) {
            throw timedOut(intentId);
        }
        return remaining;
    }

    public static CommonException timedOut(String intentId) {
        return new CommonException("Intent deletion deadline expired for " + intentId, ResponseConsts.RESPONSE_ERROR);
    }
}
