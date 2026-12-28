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
package org.apache.hc.core5.http2.impl;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.message.BasicHeader;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class TestDefaultH2TrailersConverter {

    @Test
    void testConvertInbound() throws Exception {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        final List<? extends Header> trailers = converter.convertInbound(Arrays.asList(
                new BasicHeader("checksum", "abc"),
                new BasicHeader("x-foo", "a b\tc"),
                new BasicHeader("x-bar", "")));
        Assertions.assertThat(trailers).hasSize(3);
        Assertions.assertThat(trailers.get(0))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("checksum", "abc"));
        Assertions.assertThat(trailers.get(1))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("x-foo", "a b\tc"));
        Assertions.assertThat(trailers.get(2))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("x-bar", ""));
    }

    @Test
    void testConvertInboundRejectsPseudoHeaders() {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        Assertions.assertThatThrownBy(() ->
                converter.convertInbound(Collections.singletonList(
                        new BasicHeader(":status", "200"))))
                .isInstanceOf(ProtocolException.class);
    }

    @Test
    void testConvertInboundRejectsInvalidNames() {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        for (final String name : new String[] {"X-Foo", "x foo", "x:foo", "x\r\nfoo", "x\u007ffoo"}) {
            Assertions.assertThatThrownBy(() ->
                    converter.convertInbound(Collections.singletonList(
                            new BasicHeader(name, "bar")))).as(name)
                    .isInstanceOf(ProtocolException.class);
        }
    }

    @Test
    void testConvertInboundRejectsInvalidValues() {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        for (final String value : new String[] {"1\r\nx-bar: 2", "1\n2", "1\r2", "1\u00002", " 1", "1\t"}) {
            Assertions.assertThatThrownBy(() ->
                    converter.convertInbound(Collections.singletonList(
                            new BasicHeader("x-foo", value)))).as(value).isInstanceOf(ProtocolException.class);
        }
    }

    @Test
    void testConvertOutbound() throws Exception {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        final List<? extends Header> trailers = converter.convertOutbound(Arrays.asList(
                new BasicHeader("CheckSum", "abc"),
                new BasicHeader("X-Foo", "a b\tc"),
                new BasicHeader("x-bAr", "")));
        Assertions.assertThat(trailers).hasSize(3);
        Assertions.assertThat(trailers.get(0))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("checksum", "abc"));
        Assertions.assertThat(trailers.get(1))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("x-foo", "a b\tc"));
        Assertions.assertThat(trailers.get(2))
                .extracting(h -> Assertions.tuple(h.getName(), h.getValue()))
                .isEqualTo(Assertions.tuple("x-bar", ""));
    }

    @Test
    void testConvertOutboundRejectsInvalidNames() {
        final DefaultH2TrailersConverter converter = new DefaultH2TrailersConverter();
        for (final String name : new String[] {":status", "x foo", "x:foo", "x\r\nfoo", "x\u007ffoo"}) {
            Assertions.assertThatThrownBy(() ->
                            converter.convertOutbound(Collections.singletonList(
                                    new BasicHeader(name, "bar")))).as(name)
                    .isInstanceOf(ProtocolException.class);
        }
    }

}
