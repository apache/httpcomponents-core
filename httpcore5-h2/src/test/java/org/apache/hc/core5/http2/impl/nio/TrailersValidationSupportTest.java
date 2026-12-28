/*
 * ====================================================================
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 * ====================================================================
 *
 * This software consists of voluntary contributions made by many
 * individuals on behalf of the Apache Software Foundation.  For more
 * information on the Apache Software Foundation, please see
 * <http://www.apache.org/>.
 *
 */
package org.apache.hc.core5.http2.impl.nio;

import java.util.Arrays;
import java.util.Collections;

import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.message.BasicHeader;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class TestTrailersValidationSupport {

    @Test
    void testVerifyInboundAcceptsRegularTrailers() throws Exception {
        TrailersValidationSupport.verify(Arrays.asList(
                new BasicHeader("checksum", "abc"),
                new BasicHeader("x-foo", "bar")));
    }

    @Test
    void testVerifyInboundRejectsPseudoHeaders() {
        Assertions.assertThatThrownBy(() ->
                TrailersValidationSupport.verify(Collections.singletonList(
                        new BasicHeader(":status", "200")))).isInstanceOf(ProtocolException.class);
    }

    @Test
    void testVerifyInboundRejectsInvalidNames() {
        for (final String name : new String[] {"X-Foo", "x foo", "x:foo", "x\r\nfoo", "x\u007ffoo"}) {
            Assertions.assertThatThrownBy(() ->
                    TrailersValidationSupport.verifyInbound(Collections.singletonList(
                            new BasicHeader(name, "bar")))).as(name).isInstanceOf(ProtocolException.class);
        }
    }

    @Test
    void testVerifyInboundRejectsInvalidValues() {
        for (final String value : new String[] {"1\r\nx-bar: 2", "1\n2", "1\r2", "1\u00002", " 1", "1\t"}) {
            Assertions.assertThatThrownBy(() ->
                    TrailersValidationSupport.verifyInbound(Collections.singletonList(
                            new BasicHeader("x-foo", value)))).as(value).isInstanceOf(ProtocolException.class);
        }
    }

    @Test
    void testVerifyInboundAcceptsValidNamesAndValues() throws Exception {
        TrailersValidationSupport.verifyInbound(null);
        TrailersValidationSupport.verifyInbound(Arrays.asList(
                new BasicHeader("x-foo", "a b\tc"),
                new BasicHeader("x-bar", "")));
    }
}
