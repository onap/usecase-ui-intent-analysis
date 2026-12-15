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
package org.onap.usecaseui.intentanalysis.adapters.so;

import org.onap.usecaseui.intentanalysis.bean.models.CCVPNInstance;
import org.onap.usecaseui.intentanalysis.bean.models.ResultHeader;
import org.springframework.stereotype.Service;

import java.util.Map;

public interface SOService {

    int createCCVPNInstance(CCVPNInstance instance);

    int deleteIntentInstance(String instanceId);

    int deleteIntentInstance(String instanceId, long deadlineNanos);

    ResultHeader createIntentInstance(Map<String, Object> params);
}
