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
package org.onap.usecaseui.intentanalysis.controller;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.onap.usecaseui.intentanalysis.bean.models.Intent;
import org.onap.usecaseui.intentanalysis.bean.models.ResultHeader;
import org.onap.usecaseui.intentanalysis.common.ResponseConsts;
import org.onap.usecaseui.intentanalysis.exception.CommonException;
import org.onap.usecaseui.intentanalysis.formatintentinputMgt.FormatIntentInputManagementFunction;
import org.onap.usecaseui.intentanalysis.service.IntentService;

import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class IntentControllerTest {

    @InjectMocks
    IntentController intentController;
    @Mock
    IntentService intentService;
    @Mock
    FormatIntentInputManagementFunction formatIntentInputManagementFunction;


    @Test
    public void testGetIntentList() {
        intentController.getIntentList();
        verify(intentService, times(1)).getIntentList();
    }

    @Test
    public void testGetIntentById() {
        intentController.getIntentById("test-intent");
        verify(intentService).getIntent("test-intent");
    }

    @Test
    public void testCreateIntent() {
        Intent intent = new Intent();
        intent.setIntentName("cllBussinessIntent");
        intentController.createIntent(intent);
        verify(formatIntentInputManagementFunction, times(1)).receiveIntentAsOwner(any());

    }

    @Test
    public void testCreateIntentCommonException() {
        Intent intent = new Intent();
        intent.setIntentName("cllBussinessIntent");
        doThrow(new CommonException("Invalid intent", ResponseConsts.RET_FIND_CORRESPONDING_FAIL))
                .when(formatIntentInputManagementFunction).receiveIntentAsOwner(any());

        ResultHeader result = intentController.createIntent(intent).getResult_header();
        Assert.assertEquals(ResponseConsts.RET_FIND_CORRESPONDING_FAIL, result.getResult_code());
        Assert.assertEquals("Invalid intent", result.getResult_message());
    }

    @Test
    public void testUpdateIntentById() {
        Intent intent = new Intent();
        intent.setIntentId("test");
        intent.setIntentName("cllBussinessIntent");
        intentController.updateIntentById(intent.getIntentId(), intent);
        verify(formatIntentInputManagementFunction, times(1)).receiveIntentAsOwner(any());
    }

    @Test
    public void testUpdateIntentByIdCommonException() {
        Intent intent = new Intent();
        intent.setIntentName("cllBussinessIntent");
        doThrow(new CommonException("Cannot update intent", ResponseConsts.RET_UPDATE_DATA_FAIL))
                .when(formatIntentInputManagementFunction).receiveIntentAsOwner(any());

        ResultHeader result = intentController.updateIntentById("test-intent", intent).getResult_header();
        Assert.assertEquals(ResponseConsts.RET_UPDATE_DATA_FAIL, result.getResult_code());
    }

    @Test
    public void testRemoveIntentById() {
        String id = "intentId";
        intentController.removeIntentById(id);
        verify(formatIntentInputManagementFunction).deleteIntentById(id);
    }

    @Test
    public void testRemoveIntentByIdCommonException() {
        doThrow(new CommonException("Cannot find intent", ResponseConsts.RET_QUERY_DATA_EMPTY))
                .when(formatIntentInputManagementFunction).deleteIntentById("intentId");

        ResultHeader result = intentController.removeIntentById("intentId").getResult_header();
        Assert.assertEquals(ResponseConsts.RET_QUERY_DATA_EMPTY, result.getResult_code());
    }

    @Test
    public void testGetIntentListByIntentGenerateType() {
        intentController.getIntentListByIntentGenerateType("USERINPUT");
        verify(intentService).getIntentListByUserInput("USERINPUT");
    }

    @Test
    public void testGetIntentListByIntentGenerateTypeCommonException() {
        when(intentService.getIntentListByUserInput("USERINPUT"))
                .thenThrow(new CommonException("Cannot query intents", ResponseConsts.RET_QUERY_DATA_EMPTY));

        ResultHeader result = intentController.getIntentListByIntentGenerateType("USERINPUT").getResult_header();
        Assert.assertEquals(ResponseConsts.RET_QUERY_DATA_EMPTY, result.getResult_code());
    }
}
