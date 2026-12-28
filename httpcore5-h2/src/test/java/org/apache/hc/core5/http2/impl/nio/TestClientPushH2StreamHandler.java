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

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.impl.BasicHttpConnectionMetrics;
import org.apache.hc.core5.http.impl.BasicHttpTransportMetrics;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.nio.AsyncPushConsumer;
import org.apache.hc.core5.http.nio.HandlerFactory;
import org.apache.hc.core5.http.protocol.HttpCoreContext;
import org.apache.hc.core5.http.protocol.HttpProcessor;
import org.apache.hc.core5.http2.H2Error;
import org.apache.hc.core5.http2.H2StreamResetException;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TestClientPushH2StreamHandler {

    @Mock
    H2StreamChannel channel;
    @Mock
    HttpProcessor httpProcessor;
    @Mock
    AsyncPushConsumer pushConsumer;
    @Mock
    HandlerFactory<AsyncPushConsumer> pushHandlerFactory;

    ClientPushH2StreamHandler handler;

    @BeforeEach
    void prepareMocks() {
        handler = new ClientPushH2StreamHandler(
                channel, httpProcessor,
                new BasicHttpConnectionMetrics(
                        new BasicHttpTransportMetrics(), new BasicHttpTransportMetrics()),
                pushHandlerFactory,
                HttpCoreContext.create());
    }

    @Test
    void consumePromiseRefusedWhenFactoryReturnsNull() throws Exception {
        final H2StreamResetException ex = Assertions.assertThatThrownBy(() ->
                handler.consumePromise(java.util.Arrays.asList(
                        new BasicHeader(":method", "GET"),
                        new BasicHeader(":scheme", "https"),
                        new BasicHeader(":authority", "example.com"),
                        new BasicHeader(":path", "/")))).isInstanceOf(H2StreamResetException.class).asInstanceOf(InstanceOfAssertFactories.type(H2StreamResetException.class)).actual();
        Assertions.assertThat(ex.getCode()).isEqualTo(H2Error.REFUSED_STREAM.getCode());
    }

    @Test
    void consumeDataRejectedBeforeBody() {
        Assertions.assertThatThrownBy(() ->
                handler.consumeData(ByteBuffer.allocate(0), true)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void updateCapacityFailsWithoutHandler() {
        Assertions.assertThatThrownBy(handler::updateInputCapacity).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void contentLengthValid() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(java.util.Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        final List<Header> responseHeaders = Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "12"));
        handler.consumeHeader(responseHeaders, false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 }), false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1 }), true);
    }

    @Test
    void contentLengthInvalid() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(java.util.Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        final List<Header> responseHeaders = Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "12"));
        handler.consumeHeader(responseHeaders, false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 }), false);
        Assertions.assertThatThrownBy(() ->
                handler.consumeData(ByteBuffer.wrap(new byte[]{0, 1, 2}), true)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void contentLengthInvalidNoBody() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(java.util.Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        final List<Header> responseHeaders = Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "12"));
        Assertions.assertThatThrownBy(() ->
                handler.consumeHeader(responseHeaders, true)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void contentLengthInvalidTrailers() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(java.util.Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        final List<Header> responseHeaders = Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "12"));
        handler.consumeHeader(responseHeaders, false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 }), false);

        final List<Header> trailers = Collections.singletonList(new BasicHeader("trailer", "of some sort"));
        Assertions.assertThatThrownBy(() ->
                        handler.consumeHeader(trailers, true))
                .isInstanceOf(ProtocolException.class);
    }

    @Test
    void informationalPushResponseBeforeFinalResponseAccepted() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        handler.consumeHeader(Arrays.asList(
                new BasicHeader(":status", "103")), false);

        Mockito.verify(pushConsumer, Mockito.never()).consumePromise(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        handler.consumeHeader(Arrays.asList(
                new BasicHeader(":status", "200")), true);

        Mockito.verify(pushConsumer).consumePromise(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(pushConsumer).streamEnd(null);
    }

    @Test
    void informationalPushResponseWithEndStreamRejected() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        Assertions.assertThatThrownBy(() ->
                handler.consumeHeader(Arrays.asList(
                        new BasicHeader(":status", "103")), true)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void pushResponseTrailersAccepted() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        handler.consumeHeader(Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "2")), false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1 }), false);

        final List<Header> trailers = Arrays.asList(
                new BasicHeader("x-checksum", "abc123"));
        handler.consumeHeader(trailers, true);

        Mockito.verify(pushConsumer).streamEnd(trailers);
    }

    @Test
    void pushResponseTrailersWithoutEndStreamRejected() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        handler.consumeHeader(Arrays.asList(
                new BasicHeader(":status", "200")), false);

        Assertions.assertThatThrownBy(() ->
                handler.consumeHeader(Arrays.asList(
                        new BasicHeader("x-checksum", "abc123")), false)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void pushResponseContentLengthMismatchWithTrailersRejected() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));

        handler.consumeHeader(Arrays.asList(
                new BasicHeader(":status", "200"),
                new BasicHeader("content-length", "3")), false);
        handler.consumeData(ByteBuffer.wrap(new byte[] { 0, 1 }), false);

        Assertions.assertThatThrownBy(() ->
                handler.consumeHeader(Arrays.asList(
                        new BasicHeader("x-checksum", "abc123")), true)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void consumeTrailersWithInvalidValueRejected() throws Exception {
        Mockito.when(pushHandlerFactory.create(Mockito.any(), Mockito.any())).thenReturn(pushConsumer);
        handler.consumePromise(Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.com"),
                new BasicHeader(":path", "/")));
        handler.consumeHeader(Collections.singletonList(new BasicHeader(":status", "200")), false);

        final List<Header> trailers = Collections.singletonList(new BasicHeader("x-foo", "1\r\nx-bar: 2"));
        Assertions.assertThatThrownBy(() ->
                        handler.consumeHeader(trailers, true))
                .isInstanceOf(ProtocolException.class);
        Mockito.verify(pushConsumer, Mockito.never()).streamEnd(Mockito.any());
    }
}
