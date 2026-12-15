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
 *
 */
package org.onap.usecaseui.intentanalysis.clldeliveryIntentmgt.clldeliverymodule;

import org.junit.Assert;
import org.junit.Test;
import org.onap.usecaseui.intentanalysis.bean.enums.ExpectationType;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;
import org.onap.usecaseui.intentanalysis.bean.models.Expectation;
import org.onap.usecaseui.intentanalysis.bean.models.ExpectationObject;
import org.onap.usecaseui.intentanalysis.bean.models.Intent;
import org.onap.usecaseui.intentanalysis.bean.models.IntentGoalBean;

import java.util.List;

public class CLLDeliveryActuationModuleTest {

    private final CLLDeliveryActuationModule actuationModule = new CLLDeliveryActuationModule();

    @Test
    public void testUpdateIntentOperationInfo() {
        ExpectationObject originalObject = new ExpectationObject();
        originalObject.setObjectInstance(List.of("original-instance"));
        Expectation originalExpectation = new Expectation();
        originalExpectation.setExpectationObject(originalObject);
        Intent originalIntent = new Intent();
        originalIntent.setIntentExpectations(List.of(originalExpectation));

        ExpectationObject deliveryObject = new ExpectationObject();
        deliveryObject.setObjectInstance(List.of("delivery-instance"));
        Expectation deliveryExpectation = new Expectation();
        deliveryExpectation.setExpectationObject(deliveryObject);
        deliveryExpectation.setExpectationType(ExpectationType.DELIVERY);
        Intent deliveryIntent = new Intent();
        deliveryIntent.setIntentName("CLL Delivery Intent");
        deliveryIntent.setIntentExpectations(List.of(deliveryExpectation));

        actuationModule.updateIntentOperationInfo(originalIntent, new IntentGoalBean(deliveryIntent, IntentGoalType.CREATE));

        Assert.assertEquals(List.of("delivery-instance"), originalObject.getObjectInstance());
    }

    @Test
    public void testGetInstanceId() {
        Assert.assertTrue(actuationModule.getInstanceId().matches("[1-9][0-9]{15}"));
    }
}
