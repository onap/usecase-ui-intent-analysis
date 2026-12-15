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
package org.onap.usecaseui.intentanalysis.cllBusinessIntentMgt;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.onap.usecaseui.intentanalysis.bean.enums.ExpectationType;
import org.onap.usecaseui.intentanalysis.bean.enums.IntentGoalType;
import org.onap.usecaseui.intentanalysis.bean.enums.ObjectType;
import org.onap.usecaseui.intentanalysis.bean.models.*;
import org.onap.usecaseui.intentanalysis.cllBusinessIntentMgt.cllBusinessModule.CLLBusinessActuationModule;
import org.onap.usecaseui.intentanalysis.cllBusinessIntentMgt.cllBusinessModule.CLLBusinessDecisionModule;
import org.onap.usecaseui.intentanalysis.cllBusinessIntentMgt.cllBusinessModule.CLLBusinessKnowledgeModule;
import org.onap.usecaseui.intentanalysis.clldeliveryIntentmgt.CLLDeliveryIntentManagementFunction;
import org.onap.usecaseui.intentanalysis.exception.CommonException;
import org.onap.usecaseui.intentanalysis.formatintentinputMgt.formatintentinputModule.FormatIntentInputActuationModule;
import org.onap.usecaseui.intentanalysis.formatintentinputMgt.formatintentinputModule.FormatIntentInputDecisionModule;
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
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class CLLBusinessIntentManagementFunctionTest {
    @InjectMocks
    CLLBusinessIntentManagementFunction cllBusinessIntentManagementFunction;
    KnowledgeModule knowledgeModule = mock(CLLBusinessKnowledgeModule.class);
    DecisionModule decisionModule = mock(CLLBusinessDecisionModule.class);
    ActuationModule actuationModule = mock(CLLBusinessActuationModule.class);
    @Mock
    CLLDeliveryIntentManagementFunction cllDeliveryIntentManagementFunction;
    @Mock
    public IntentContextService intentContextService;
    @Mock
    IntentInterfaceService intentInterfaceService;
    @Mock
    ApplicationContext applicationContext;
    @Mock
    ContextService contextService;
    @Mock
    IntentService intentService;
    @Mock
    IntentEventRecordService intentEventRecordService;

    Intent intent = new Intent();
    IntentGoalBean intentGoalBean = new IntentGoalBean();

    @Before
    public void before() throws Exception {
        intent.setIntentName("cllIntent");
        intent.setIntentId("12345");
        List<Expectation> expectationList = new ArrayList<>();

        Expectation delivery = new Expectation();
        delivery.setExpectationId("12345-delivery");
        delivery.setExpectationName("deliveryExpectation");
        delivery.setExpectationType(ExpectationType.DELIVERY);
        ExpectationObject expectationObject = new ExpectationObject();
        expectationObject.setObjectType(ObjectType.SLICING);
        //expetationTarget  Context  FulfillmentInfo is empty
        delivery.setExpectationObject(expectationObject);
        expectationList.add(delivery);

        Expectation assurance = new Expectation();
        assurance.setExpectationId("12345-assurance");
        assurance.setExpectationName("assuranceExpectation");
        assurance.setExpectationType(ExpectationType.ASSURANCE);
        ExpectationObject expectationObject1 = new ExpectationObject();
        expectationObject1.setObjectType(ObjectType.CCVPN);
        //expetationTarget  Context  FulfillmentInfo  is empty
        assurance.setExpectationObject(expectationObject1);
        expectationList.add(assurance);

        intent.setIntentExpectations(expectationList);
        intentGoalBean.setIntent(intent);
        intentGoalBean.setIntentGoalType(IntentGoalType.CREATE);
    }

    @Test
    public void testDetection() {
        cllBusinessIntentManagementFunction.detection(intentGoalBean);
        Assert.assertTrue(true);
    }
    @Test
    public void testInvestigation() {
        cllBusinessIntentManagementFunction.investigation(intentGoalBean);
        Assert.assertTrue(true);
    }

    @Test
    public void testImplementIntentUpdate() {
        LinkedHashMap<IntentGoalBean, IntentManagementFunction> map = new LinkedHashMap<>();
        intentGoalBean.setIntentGoalType(IntentGoalType.UPDATE);
        map.put(intentGoalBean, cllDeliveryIntentManagementFunction);
        cllBusinessIntentManagementFunction.implementIntent(intent, map);
        Assert.assertTrue(true);
    }

    @Test
    public void testImplementIntentDelete() {
        LinkedHashMap<IntentGoalBean, IntentManagementFunction> map = new LinkedHashMap<>();
        intentGoalBean.setIntentGoalType(IntentGoalType.DELETE);
        map.put(intentGoalBean, cllDeliveryIntentManagementFunction);
        cllBusinessIntentManagementFunction.implementIntent(intent, map);
        Assert.assertTrue(true);
    }

    @Test
    public void testDeleteDoesNotAcceptALegacySuccessRecordForAMissingChild() {
        intentGoalBean.setIntentGoalType(IntentGoalType.DELETE);
        Condition childId = new Condition();
        childId.setConditionValue("expected-child");
        Context children = new Context();
        children.setContextName("subIntent info");
        children.setContextConditions(List.of(childId));
        intent.setIntentContexts(List.of(children));
        IntentEventRecord legacyRecord = new IntentEventRecord();
        legacyRecord.setIntentId("expected-child");
        legacyRecord.setIntentStatus("success");
        when(decisionModule.investigationDeleteProcess(any())).thenReturn(new LinkedHashMap<>());
        when(intentEventRecordService.getRecordByPid(intent.getIntentId(), IntentGoalType.DELETE.name()))
                .thenReturn(List.of(legacyRecord));
        cllBusinessIntentManagementFunction.setActuationModule(actuationModule);
        cllBusinessIntentManagementFunction.setDecisionModule(decisionModule);
        cllBusinessIntentManagementFunction.setDeleteTimeoutMillis(1000);

        CommonException timeout = Assert.assertThrows(CommonException.class, () ->
                cllBusinessIntentManagementFunction.receiveIntentAsHandler(
                        intent, intentGoalBean, cllBusinessIntentManagementFunction));

        Assert.assertTrue(timeout.getMessage().contains("expected-child"));
        verify(actuationModule, never()).deleteIntentToDb(any());
    }

}