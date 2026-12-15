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
package org.onap.usecaseui.intentanalysis.bean.models;

import java.util.concurrent.CompletableFuture;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;

@Data
public class IntentGoalBean {
    private Intent intent;
    private IntentGoalType intentGoalType;
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private CompletableFuture<Void> deletionCompletion;
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private long deletionDeadlineNanos;
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private boolean deferLocalDeletion;

    public boolean isRequireSuccessfulDeletion() {
        return deletionCompletion != null;
    }

    public IntentGoalBean(Intent intent, IntentGoalType intentGoalType) {
        this.intent = intent;
        this.intentGoalType = intentGoalType;
    }

    public IntentGoalBean() {
    }
}
