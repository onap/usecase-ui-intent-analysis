<!--
============LICENSE_START===================================================
ONAP - UUI
============================================================================
Copyright (C) 2022 Huawei Technologies Co., Ltd. All rights reserved.
============================================================================
Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
============LICENSE_END=====================================================
-->

# Intent Analysis Server

This source repository contains the ONAP UUI Intent Analysis server.

## CCVPN intent deletion

Deploy the UUI Server confirmed-delete endpoint and the Slice Analysis
assurance-status endpoint before deploying this version of Intent Analysis.
An explicit DELETE retains the intent if SO cannot confirm teardown or Slice
Analysis cannot confirm that assurance is disabled.

Intent Analysis obtains the assurance state from `rest.slice-analysis.base-url`.
The default is `http://dcae-slice-analysis-ms:8080/`. Set the URL to your Slice
Analysis service with a trailing slash when its host or port differs.
Set `intent.delete.timeout-ms` to configure the explicit DELETE deadline.
The default is 300000 milliseconds.
