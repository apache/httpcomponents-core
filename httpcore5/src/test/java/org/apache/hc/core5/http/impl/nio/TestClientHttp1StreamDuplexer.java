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

package org.apache.hc.core5.http.impl.nio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.impl.HttpProcessors;
import org.apache.hc.core5.http.message.BasicHttpRequest;
import org.apache.hc.core5.http.nio.AsyncClientExchangeHandler;
import org.apache.hc.core5.http.nio.RequestChannel;
import org.apache.hc.core5.http.nio.command.RequestExecutionCommand;
import org.apache.hc.core5.http.protocol.HttpCoreContext;
import org.apache.hc.core5.reactor.ProtocolIOSession;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestClientHttp1StreamDuplexer {

    private static final String SURPLUS = "HTTP/1.1 302 Found\r\nLocation: /elsewhere\r\nX-Ignore: ";

    @Mock
    private ProtocolIOSession ioSession;
    @Mock
    private AsyncClientExchangeHandler exchangeHandler;

    private ClientHttp1StreamDuplexer duplexer;

    @BeforeEach
    void setup() throws Exception {
        Mockito.when(ioSession.getLock()).thenReturn(new ReentrantLock());
        Mockito.when(ioSession.write(ArgumentMatchers.any())).thenAnswer(invocation -> {
            final ByteBuffer src = invocation.getArgument(0);
            final int n = src.remaining();
            src.position(src.limit());
            return n;
        });
        duplexer = new ClientHttp1StreamDuplexerFactory(
                HttpProcessors.client(), null, null, null, null, null, null).create(ioSession);
    }

    private void execute(final HttpRequest request) throws Exception {
        Mockito.doAnswer(invocation -> {
            final RequestChannel channel = invocation.getArgument(0);
            channel.sendRequest(request, null, invocation.getArgument(1));
            return null;
        }).when(exchangeHandler).produceRequest(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.when(ioSession.poll())
                .thenReturn(new RequestExecutionCommand(exchangeHandler, HttpCoreContext.create()))
                .thenReturn(null);
        duplexer.onConnect();
        duplexer.onOutput();
    }

    private void receive(final String s) throws Exception {
        duplexer.onInput(ByteBuffer.wrap(s.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void testConnectionKeptAlive() throws Exception {
        execute(new BasicHttpRequest(Method.GET, new HttpHost("somehost"), "/"));
        receive("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n123");

        Mockito.verify(exchangeHandler).streamEnd(ArgumentMatchers.any());
        Mockito.verify(ioSession, Mockito.never()).close();
        Assertions.assertThat(duplexer.isOpen()).isTrue();
    }

    @Test
    void testDataAfterResponseWithBody() throws Exception {
        execute(new BasicHttpRequest(Method.GET, new HttpHost("somehost"), "/"));
        Assertions.assertThatThrownBy(() -> receive("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n123" + SURPLUS))
                .isInstanceOf(ProtocolException.class);

        // must not be available for re-use by the time the exchange is reported as complete
        final InOrder inOrder = Mockito.inOrder(ioSession, exchangeHandler);
        inOrder.verify(ioSession).close();
        inOrder.verify(exchangeHandler).streamEnd(ArgumentMatchers.any());
        Assertions.assertThat(duplexer.isOpen()).isFalse();
    }

    @Test
    void testDataAfterResponseWithoutBody() throws Exception {
        execute(new BasicHttpRequest(Method.HEAD, new HttpHost("somehost"), "/"));
        Assertions.assertThatThrownBy(() -> receive("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n" + SURPLUS))
                .isInstanceOf(ProtocolException.class);

        final InOrder inOrder = Mockito.inOrder(ioSession, exchangeHandler);
        inOrder.verify(ioSession).close();
        inOrder.verify(exchangeHandler).consumeResponse(ArgumentMatchers.any(), ArgumentMatchers.isNull(), ArgumentMatchers.any());
        Assertions.assertThat(duplexer.isOpen()).isFalse();
    }

    @Test
    void testDataAfterConnectResponse() throws Exception {
        execute(new BasicHttpRequest(Method.CONNECT, new HttpHost("somehost"), "somehost:443"));
        Assertions.assertThatThrownBy(() -> receive("HTTP/1.1 200 Connection established\r\n\r\n" + SURPLUS))
                .isInstanceOf(ProtocolException.class);
        Assertions.assertThat(duplexer.isOpen()).isFalse();
    }

    @Test
    void testDataWhileIdle() throws Exception {
        execute(new BasicHttpRequest(Method.GET, new HttpHost("somehost"), "/"));
        receive("HTTP/1.1 204 No Content\r\n\r\n");
        Assertions.assertThat(duplexer.isOpen()).isTrue();

        Assertions.assertThatThrownBy(() -> receive(SURPLUS)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void testInformationalResponseFollowedByFinalResponse() throws Exception {
        execute(new BasicHttpRequest(Method.GET, new HttpHost("somehost"), "/"));
        receive("HTTP/1.1 103 Early Hints\r\n\r\nHTTP/1.1 204 No Content\r\n\r\n");

        Mockito.verify(exchangeHandler).consumeInformation(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.verify(exchangeHandler).consumeResponse(ArgumentMatchers.any(), ArgumentMatchers.isNull(), ArgumentMatchers.any());
        Assertions.assertThat(duplexer.isOpen()).isTrue();
    }

}
