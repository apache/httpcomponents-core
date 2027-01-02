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

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.stream.IntStream;

import org.apache.hc.core5.function.Supplier;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.config.CharCodingConfig;
import org.apache.hc.core5.http.impl.CharCodingSupport;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.nio.AsyncClientExchangeHandler;
import org.apache.hc.core5.http.nio.AsyncPushConsumer;
import org.apache.hc.core5.http.nio.AsyncPushProducer;
import org.apache.hc.core5.http.nio.AsyncServerExchangeHandler;
import org.apache.hc.core5.http.nio.HandlerFactory;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.http.protocol.HttpProcessor;
import org.apache.hc.core5.http2.H2ConnectionException;
import org.apache.hc.core5.http2.H2Error;
import org.apache.hc.core5.http2.H2StreamResetException;
import org.apache.hc.core5.http2.H2StreamTimeoutException;
import org.apache.hc.core5.http2.WritableByteChannelMock;
import org.apache.hc.core5.http2.config.H2Config;
import org.apache.hc.core5.http2.config.H2Param;
import org.apache.hc.core5.http2.config.H2Setting;
import org.apache.hc.core5.http2.frame.DefaultFrameFactory;
import org.apache.hc.core5.http2.frame.FrameConsts;
import org.apache.hc.core5.http2.frame.FrameFactory;
import org.apache.hc.core5.http2.frame.FrameFlag;
import org.apache.hc.core5.http2.frame.FrameType;
import org.apache.hc.core5.http2.frame.RawFrame;
import org.apache.hc.core5.http2.frame.StreamIdGenerator;
import org.apache.hc.core5.http2.hpack.HPackDecoder;
import org.apache.hc.core5.http2.hpack.HPackEncoder;
import org.apache.hc.core5.http2.hpack.HPackException;
import org.apache.hc.core5.reactor.ProtocolIOSession;
import org.apache.hc.core5.util.ByteArrayBuffer;
import org.apache.hc.core5.util.Timeout;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TestAbstractH2StreamMultiplexer {

    private static final FrameFactory FRAME_FACTORY = DefaultFrameFactory.INSTANCE;

    @Mock(strictness = Mock.Strictness.LENIENT)
    ProtocolIOSession protocolIOSession;
    @Mock
    Lock lock;
    @Mock
    HttpProcessor httpProcessor;
    @Mock
    H2StreamListener h2StreamListener;
    @Mock
    H2StreamHandler streamHandler;
    @Captor
    ArgumentCaptor<List<Header>> headersCaptor;
    @Captor
    ArgumentCaptor<Exception> exceptionCaptor;

    @BeforeEach
    void prepareMocks() {
        Mockito.when(protocolIOSession.getLock()).thenReturn(lock);
    }

    static class H2StreamMultiplexerImpl extends AbstractH2StreamMultiplexer {

        private Supplier<H2StreamHandler> streamHandlerSupplier;

        public H2StreamMultiplexerImpl(
                final ProtocolIOSession ioSession,
                final FrameFactory frameFactory,
                final StreamIdGenerator idGenerator,
                final HttpProcessor httpProcessor,
                final CharCodingConfig charCodingConfig,
                final H2Config h2Config,
                final H2StreamListener streamListener,
                final Supplier<H2StreamHandler> streamHandlerSupplier) {
            this(ioSession, frameFactory, idGenerator, httpProcessor, charCodingConfig, h2Config, streamListener,
                    streamHandlerSupplier, null, Timeout.ofSeconds(5));
        }

        public H2StreamMultiplexerImpl(
                final ProtocolIOSession ioSession,
                final FrameFactory frameFactory,
                final StreamIdGenerator idGenerator,
                final HttpProcessor httpProcessor,
                final CharCodingConfig charCodingConfig,
                final H2Config h2Config,
                final H2StreamListener streamListener,
                final Supplier<H2StreamHandler> streamHandlerSupplier,
                final Timeout validateAfterInactivity) {
            this(ioSession, frameFactory, idGenerator, httpProcessor, charCodingConfig, h2Config, streamListener,
                    streamHandlerSupplier, validateAfterInactivity, Timeout.ofSeconds(5));
        }

        public H2StreamMultiplexerImpl(
                final ProtocolIOSession ioSession,
                final FrameFactory frameFactory,
                final StreamIdGenerator idGenerator,
                final HttpProcessor httpProcessor,
                final CharCodingConfig charCodingConfig,
                final H2Config h2Config,
                final H2StreamListener streamListener,
                final Supplier<H2StreamHandler> streamHandlerSupplier,
                final Timeout validateAfterInactivity,
                final Timeout pingAckTimeout) {
            super(ioSession, frameFactory, idGenerator, httpProcessor, charCodingConfig, h2Config, streamListener,
                    validateAfterInactivity, pingAckTimeout);
            this.streamHandlerSupplier = streamHandlerSupplier;
        }

        public H2StreamMultiplexerImpl(
                final ProtocolIOSession ioSession,
                final FrameFactory frameFactory,
                final StreamIdGenerator idGenerator,
                final HttpProcessor httpProcessor,
                final CharCodingConfig charCodingConfig,
                final H2Config h2Config,
                final H2StreamListener streamListener,
                final Supplier<H2StreamHandler> streamHandlerSupplier,
                final Timeout validateAfterInactivity,
                final Timeout pingAckTimeout,
                final FrameLimitController frameLimitController) {
            super(ioSession, frameFactory, idGenerator, httpProcessor, charCodingConfig, h2Config, streamListener,
                    validateAfterInactivity, pingAckTimeout, frameLimitController);
            this.streamHandlerSupplier = streamHandlerSupplier;
        }

        @Override
        void validateSetting(final H2Param param, final int value) throws H2ConnectionException {
        }

        @Override
        H2Setting[] generateSettings(final H2Config localConfig) {
            return new H2Setting[] {
                    new H2Setting(H2Param.HEADER_TABLE_SIZE, localConfig.getHeaderTableSize()),
                    new H2Setting(H2Param.ENABLE_PUSH, localConfig.isPushEnabled() ? 1 : 0),
                    new H2Setting(H2Param.MAX_CONCURRENT_STREAMS, localConfig.getMaxConcurrentStreams()),
                    new H2Setting(H2Param.INITIAL_WINDOW_SIZE, localConfig.getInitialWindowSize()),
                    new H2Setting(H2Param.MAX_FRAME_SIZE, localConfig.getMaxFrameSize()),
                    new H2Setting(H2Param.MAX_HEADER_LIST_SIZE, localConfig.getMaxHeaderListSize())
            };
        }

        @Override
        void acceptHeaderFrame() throws H2ConnectionException {
        }

        @Override
        void acceptPushRequest() throws H2ConnectionException {
        }

        @Override
        void acceptPushFrame() throws H2ConnectionException {
        }

        @Override
        H2StreamHandler incomingRequest(final H2StreamChannel channel) {
            return streamHandlerSupplier.get();
        }

        @Override
        H2StreamHandler outgoingRequest(final H2StreamChannel channel,
                                        final AsyncClientExchangeHandler exchangeHandler,
                                        final HandlerFactory<AsyncPushConsumer> pushHandlerFactory,
                                        final HttpContext context) {
            return null;
        }

        @Override
        H2StreamHandler incomingPushPromise(final H2StreamChannel channel,
                                            final HandlerFactory<AsyncPushConsumer> pushHandlerFactory) {
            return streamHandlerSupplier.get();
        }

        @Override
        H2StreamHandler outgoingPushPromise(final H2StreamChannel channel,
                                            final AsyncPushProducer pushProducer) {
            return null;
        }

        @Override
        boolean allowGracefulAbort(final H2Stream stream) {
            return stream.isRemoteClosed() && !stream.isLocalClosed();
        }

    }

    @Test
    void testInputOneFrame() throws Exception {
        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outbuffer = new FrameOutputBuffer(16 * 1024);

        final byte[] data = new byte[FrameConsts.MIN_FRAME_SIZE];
        for (int i = 0; i < FrameConsts.MIN_FRAME_SIZE; i++) {
            data[i] = (byte)(i % 16);
        }

        final RawFrame frame = new RawFrame(FrameType.DATA.getValue(), 0, 1, ByteBuffer.wrap(data));
        outbuffer.write(frame, writableChannel);
        final byte[] bytes = writableChannel.toByteArray();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom()
                        .setMaxFrameSize(FrameConsts.MIN_FRAME_SIZE)
                        .build(),
                h2StreamListener,
                () -> streamHandler);

        Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(bytes))).isInstanceOf(H2ConnectionException.class);
        Mockito.verify(h2StreamListener).onFrameInput(
                ArgumentMatchers.same(streamMultiplexer),
                ArgumentMatchers.eq(1),
                ArgumentMatchers.any());

        Assertions.assertThatThrownBy(() -> {
            int pos = 0;
            int remaining = bytes.length;
            while (remaining > 0) {
                final int chunk = Math.min(2048, remaining);
                streamMultiplexer.onInput(ByteBuffer.wrap(bytes, pos, chunk));
                pos += chunk;
                remaining -= chunk;
            }

            Mockito.verify(h2StreamListener).onFrameInput(
                    ArgumentMatchers.same(streamMultiplexer),
                    ArgumentMatchers.eq(1),
                    ArgumentMatchers.any());
        }).isInstanceOf(H2ConnectionException.class);
    }

    @Test
    void testInputMultipleFrames() throws Exception {
        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outbuffer = new FrameOutputBuffer(16 * 1024);

        final byte[] data = new byte[FrameConsts.MIN_FRAME_SIZE];
        for (int i = 0; i < FrameConsts.MIN_FRAME_SIZE; i++) {
            data[i] = (byte)(i % 16);
        }

        final RawFrame frame1 = new RawFrame(FrameType.DATA.getValue(), 0, 1, ByteBuffer.wrap(data));
        outbuffer.write(frame1, writableChannel);
        final RawFrame frame2 = new RawFrame(FrameType.DATA.getValue(), 0, 1, ByteBuffer.wrap(data));
        outbuffer.write(frame2, writableChannel);
        final byte[] bytes = writableChannel.toByteArray();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom()
                        .setMaxFrameSize(FrameConsts.MIN_FRAME_SIZE)
                        .build(),
                h2StreamListener,
                () -> streamHandler);

        Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(bytes))).isInstanceOf(H2ConnectionException.class);
        Mockito.verify(h2StreamListener).onFrameInput(
                ArgumentMatchers.same(streamMultiplexer),
                ArgumentMatchers.eq(1),
                ArgumentMatchers.any());

        Assertions.assertThatThrownBy(() -> {
            int pos = 0;
            int remaining = bytes.length;
            while (remaining > 0) {
                final int chunk = Math.min(4096, remaining);
                streamMultiplexer.onInput(ByteBuffer.wrap(bytes, pos, chunk));
                pos += chunk;
                remaining -= chunk;
            }

            Mockito.verify(h2StreamListener).onFrameInput(
                    ArgumentMatchers.same(streamMultiplexer),
                    ArgumentMatchers.eq(1),
                    ArgumentMatchers.any());
        }).isInstanceOf(H2ConnectionException.class);
    }

    @Test
    void testInputHeaderContinuationFrame() throws Exception {
        final H2Config h2Config = H2Config.custom().setMaxFrameSize(FrameConsts.MIN_FRAME_SIZE)
                .build();

        final ByteArrayBuffer buf = new ByteArrayBuffer(19);
        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(), CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = new ArrayList<>();
        headers.add(new BasicHeader("test-header-key", "value"));
        headers.add(new BasicHeader(":status", "200"));
        encoder.encodeHeaders(buf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(2, ByteBuffer.wrap(buf.array(), 0, 10), false, false);
        outBuffer.write(headerFrame, writableChannel);
        final RawFrame continuationFrame = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(buf.array(), 10, 9), true);
        outBuffer.write(continuationFrame, writableChannel);
        final byte[] bytes = writableChannel.toByteArray();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        streamMultiplexer.onInput(ByteBuffer.wrap(bytes));
        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(false));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();
    }

    @Test
    void testZeroIncrement() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        writableChannel.reset();
        final ByteBuffer payload = ByteBuffer.allocate(4);
        payload.putInt(0);
        payload.flip();
        final RawFrame incrementFrame = new RawFrame(FrameType.WINDOW_UPDATE.getValue(), 0, 1, payload);
        outBuffer.write(incrementFrame, writableChannel);

        Assertions.assertThatCode(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).doesNotThrowAnyException();
    }

    @Test
    void testZeroIncrementConnectionWindowUpdate() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(4);
            payload.putInt(0);
            payload.flip();
            final RawFrame incrementFrame = new RawFrame(FrameType.WINDOW_UPDATE.getValue(), 0, 0, payload);

            final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                            mux.onInput(ByteBuffer.wrap(encodeFrame(incrementFrame))))
                    .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
            Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
        } finally {
            mux.close();
        }
    }

    @Test
    void testInvalidInitialWindowSizeSettingIsFlowControlError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.INITIAL_WINDOW_SIZE.getCode());
            payload.putInt(-1);
            payload.flip();
            final RawFrame settingsFrame = new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload);

            final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                            mux.onInput(ByteBuffer.wrap(encodeFrame(settingsFrame))))
                    .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
            Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.FLOW_CONTROL_ERROR);
        } finally {
            mux.close();
        }
    }

    @Test
    void testIncrementOverflow() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        writableChannel.reset();
        final RawFrame incrementFrame1 = FRAME_FACTORY.createWindowUpdate(1, 100);
        outBuffer.write(incrementFrame1, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame incrementFrame2 = FRAME_FACTORY.createWindowUpdate(1, 0x7fffffff - 50);
        outBuffer.write(incrementFrame2, writableChannel);
        Assertions.assertThatCode(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).doesNotThrowAnyException();
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        final Exception exception = exceptionCaptor.getValue();
        Assertions.assertThat(exception).isInstanceOf(H2StreamResetException.class);
        Assertions.assertThat(H2Error.getByCode(((H2StreamResetException) exception).getCode())).isEqualTo(H2Error.FLOW_CONTROL_ERROR);
    }

    @Test
    void testHeadersAfterEndOfStream() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame1 = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame1, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        writableChannel.reset();
        final RawFrame headerFrame2 = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame2, writableChannel);

        // Treat the first occurrence as a stream error
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamResetException.class);

        writableChannel.reset();
        final RawFrame headerFrame3 = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame3, writableChannel);

        // Treat subsequent occurrences as a connection-wide protocol error
        final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
        Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.STREAM_CLOSED);
    }

    @Test
    void testDataAfterEndOfStream() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame1 = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame1, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        writableChannel.reset();
        final RawFrame dataFrame1 = FRAME_FACTORY.createData(1, ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 0}), true);
        outBuffer.write(dataFrame1, writableChannel);

        // Treat the first occurrence as a stream error
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamResetException.class);

        writableChannel.reset();
        final RawFrame dataFrame2 = FRAME_FACTORY.createData(1, ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 0}), true);
        outBuffer.write(dataFrame2, writableChannel);

        // Treat subsequent occurrences as a connection-wide protocol error
        final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
        Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.STREAM_CLOSED);
    }

    @Test
    void testContinuationAfterEndOfStream() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame1 = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        outBuffer.write(headerFrame1, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        writableChannel.reset();
        final RawFrame continuationFrame = FRAME_FACTORY.createContinuation(1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true);
        outBuffer.write(continuationFrame, writableChannel);

        final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
        Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
    }


    @Test
    void testInputHeaderContinuationFramesNoLimit() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setMaxContinuations(Integer.MAX_VALUE)
                .build();

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(19);
        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(), CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = new ArrayList<>();
        headers.add(new BasicHeader(":status", "200"));
        for (int i = 1; i <= 100; i++) {
            headers.add(new BasicHeader("test-header-key-" + i, "value-" + i));
        }
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        Assertions.assertThat(headerBuf.length() > 750).isTrue();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(2, ByteBuffer.wrap(headerBuf.array(), 0, 250), false, false);
        outBuffer.write(headerFrame, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame1 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 250, 250), false);
        outBuffer.write(continuationFrame1, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame2 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 500, 250), false);
        outBuffer.write(continuationFrame2, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame3 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 750, headerBuf.length() - 750), true);
        outBuffer.write(continuationFrame3, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(false));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();
    }

    @Test
    void testInputHeaderContinuationFramesMaxLimit() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setMaxContinuations(2)
                .build();

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(19);
        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(), CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = new ArrayList<>();
        headers.add(new BasicHeader(":status", "200"));
        for (int i = 1; i <= 100; i++) {
            headers.add(new BasicHeader("test-header-key-" + i, "value-" + i));
        }
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        Assertions.assertThat(headerBuf.length() > 750).isTrue();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(2, ByteBuffer.wrap(headerBuf.array(), 0, 250), false, false);
        outBuffer.write(headerFrame, writableChannel);

        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame1 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 250, 250), false);
        outBuffer.write(continuationFrame1, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame2 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 500, 250), false);
        outBuffer.write(continuationFrame2, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame continuationFrame3 = FRAME_FACTORY.createContinuation(2, ByteBuffer.wrap(headerBuf.array(), 750, headerBuf.length() - 750), true);
        outBuffer.write(continuationFrame3, writableChannel);

        Assertions.assertThatThrownBy(() ->
                streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class);
    }

    @Test
    void testStreamRemoteReset() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = streamMultiplexer.createChannel(1);
        final H2Stream stream = streamMultiplexer.createStream(channel, streamHandler);

        final ByteArrayBuffer buf = new ByteArrayBuffer(19);
        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(), CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = new ArrayList<>();
        headers.add(new BasicHeader(":status", "200"));
        encoder.encodeHeaders(buf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(buf.array(), 0, 10), true, false);
        outBuffer.write(headerFrame, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Assertions.assertThat(stream.isRemoteClosed()).isFalse();
        Assertions.assertThat(stream.isLocalClosed()).isFalse();

        final RawFrame resetFrame = FRAME_FACTORY.createResetStream(1, H2Error.NO_ERROR);
        outBuffer.write(resetFrame, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Assertions.assertThat(stream.isRemoteClosed()).isTrue();
        Assertions.assertThat(stream.isLocalClosed()).isTrue();

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamResetException.class);
    }

    @Test
    void testStreamRemoteResetNoErrorRemoteAlreadyClosed() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .build();

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = streamMultiplexer.createChannel(1);
        final H2Stream stream = streamMultiplexer.createStream(channel, streamHandler);

        final ByteArrayBuffer buf = new ByteArrayBuffer(19);
        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(), CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = new ArrayList<>();
        headers.add(new BasicHeader(":status", "200"));
        encoder.encodeHeaders(buf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1, ByteBuffer.wrap(buf.array(), 0, 10), true, false);
        outBuffer.write(headerFrame, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        writableChannel.reset();
        final RawFrame dataFrame = FRAME_FACTORY.createData(1, ByteBuffer.wrap(new byte[] { 'D', 'o', 'n', 'e'}), true);
        outBuffer.write(dataFrame, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Assertions.assertThat(stream.isRemoteClosed()).isTrue();
        Assertions.assertThat(stream.isLocalClosed()).isFalse();

        writableChannel.reset();
        final RawFrame resetFrame = FRAME_FACTORY.createResetStream(1, H2Error.NO_ERROR);
        outBuffer.write(resetFrame, writableChannel);
        streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Assertions.assertThat(stream.isRemoteClosed()).isTrue();
        Assertions.assertThat(stream.isLocalClosed()).isTrue();

        Mockito.verify(streamHandler, Mockito.never()).failed(ArgumentMatchers.any());
    }

    @Test
    void testPriorityUpdateInputAccepted() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().setMaxFrameSize(FrameConsts.MIN_FRAME_SIZE).build(),
                h2StreamListener,
                () -> streamHandler);

        // Make stream id=1 "seen" so lookupSeen(1) does not fail.
        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        final WritableByteChannelMock writable = new WritableByteChannelMock(1024);
        final FrameOutputBuffer fob = new FrameOutputBuffer(16 * 1024);

        final byte[] ascii = "u=3,i".getBytes(StandardCharsets.US_ASCII);
        final ByteBuffer payload = ByteBuffer.allocate(4 + ascii.length);
        payload.putInt(1); // prioritized stream id = 1
        payload.put(ascii);
        payload.flip();

        final RawFrame priUpd = new RawFrame(FrameType.PRIORITY_UPDATE.getValue(), 0, 0, payload);
        fob.write(priUpd, writable);
        final byte[] bytes = writable.toByteArray();

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(bytes))).doesNotThrowAnyException();

        Mockito.verify(h2StreamListener).onFrameInput(
                ArgumentMatchers.same(mux),
                ArgumentMatchers.eq(0),
                ArgumentMatchers.any());
    }

    @Test
    void testPriorityUpdateInputRejectedForUnseenStream() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().setMaxFrameSize(FrameConsts.MIN_FRAME_SIZE).build(),
                h2StreamListener,
                () -> streamHandler);

        final WritableByteChannelMock writable = new WritableByteChannelMock(1024);
        final FrameOutputBuffer fob = new FrameOutputBuffer(16 * 1024);

        final byte[] ascii = "u=3,i".getBytes(StandardCharsets.US_ASCII);
        final ByteBuffer payload = ByteBuffer.allocate(4 + ascii.length);
        payload.putInt(1); // prioritized stream id = 1 (unseen)
        payload.put(ascii);
        payload.flip();

        final RawFrame priUpd = new RawFrame(FrameType.PRIORITY_UPDATE.getValue(), 0, 0, payload);
        fob.write(priUpd, writable);
        final byte[] bytes = writable.toByteArray();

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(bytes)))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(ex.getMessage()).isEqualTo("Unexpected stream id: 1");
    }


    // Helper: minimal stream handler that sends our headers once
    static final class PriorityHeaderSender implements H2StreamHandler {
        private final H2StreamChannel channel;
        private final List<Header> headers;
        private final boolean endStream;
        private boolean sent;
        PriorityHeaderSender(final H2StreamChannel channel,
                             final List<Header> headers,
                             final boolean endStream) {
            this.channel = channel;
            this.headers = headers;
            this.endStream = endStream;
            this.sent = false;
        }
        @Override public HandlerFactory<AsyncPushConsumer> getPushHandlerFactory() { return null; }
        @Override public boolean isOutputReady() { return !sent; }
        @Override public void produceOutput() throws IOException, HttpException {
            if (!sent) {
                channel.submit(headers, endStream);
                sent = true;
            }
        }
        @Override public void outputAborted() { }
        @Override public void consumePromise(final List<Header> headers) { }
        @Override public void consumeHeader(final List<Header> headers, final boolean endStream) { }
        @Override public void updateInputCapacity() { }
        @Override public void consumeData(final ByteBuffer src, final boolean endStream) { }
        @Override public void handle(final org.apache.hc.core5.http.HttpException ex, final boolean endStream) throws org.apache.hc.core5.http.HttpException, IOException { throw ex; }
        @Override public void failed(final Exception cause) { }
        @Override public void releaseResources() { }
    }

    // 2) Client emits PRIORITY_UPDATE BEFORE HEADERS when Priority header present
    @Test
    void testSubmitWithPriorityHeaderEmitsPriorityUpdateBeforeHeaders() throws Exception {
        // Capture writes
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2Config h2Config = H2Config.custom().build();
        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, h2Config, h2StreamListener, () -> streamHandler);

        // Start connection (sends our SETTINGS)
        mux.onConnect();
        writes.clear(); // ignore noise from onConnect

        // Pretend server SETTINGS includes NO_RFC7540=1 (opts in to new scheme)
        final WritableByteChannelMock writable = new WritableByteChannelMock(256);
        final FrameOutputBuffer fob = new FrameOutputBuffer(16 * 1024);
        final ByteBuffer pl = ByteBuffer.allocate(6);
        pl.putShort((short) 0x0009); // SETTINGS_NO_RFC7540_PRIORITIES
        pl.putInt(1);
        pl.flip();
        final RawFrame incomingSettings = new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, pl);
        fob.write(incomingSettings, writable);
        mux.onInput(ByteBuffer.wrap(writable.toByteArray()));
        writes.clear(); // drop the ACK we sent

        // Create a locally-initiated stream and a handler that will submit headers with Priority
        final H2StreamChannel ch = mux.createChannel(1);
        final List<Header> reqHeaders = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(HttpHeaders.PRIORITY, "u=3,i")
        );
        mux.createStream(ch, new PriorityHeaderSender(ch, reqHeaders, true));

        // Drive output so the handler submits
        mux.onOutput();

        // Stitch captured bytes and parse frames
        final int total = writes.stream().mapToInt(a -> a.length).sum();
        final byte[] all = new byte[total];
        int pos = 0;
        for (final byte[] a : writes) { System.arraycopy(a, 0, all, pos, a.length); pos += a.length; }
        final List<FrameStub> frames = parseFrames(all);

        // Find first PRIORITY_UPDATE (type 0x10, sid 0) and first HEADERS for stream 1
        int idxPriUpd = -1, idxHeaders = -1;
        for (int i = 0; i < frames.size(); i++) {
            final FrameStub f = frames.get(i);
            if (idxPriUpd < 0 && f.type == FrameType.PRIORITY_UPDATE.getValue() && f.streamId == 0) idxPriUpd = i;
            if (idxHeaders < 0 && f.type == FrameType.HEADERS.getValue() && f.streamId == 1) idxHeaders = i;
        }
        Assertions.assertThat(idxPriUpd >= 0).withFailMessage("PRIORITY_UPDATE not emitted").isTrue();
        Assertions.assertThat(idxHeaders >= 0).withFailMessage("HEADERS not emitted").isTrue();
        Assertions.assertThat(idxPriUpd < idxHeaders).withFailMessage("PRIORITY_UPDATE must precede HEADERS").isTrue();
    }

    // 3) Optional policy: suppress emission when peer’s first SETTINGS omits 0x9
    @Test
    void testPriorityUpdateSuppressedAfterSettingsWithoutNoH2() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> { final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] c = new byte[b.remaining()]; b.get(c); writes.add(c); return c.length; });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.custom().build(),
                h2StreamListener, () -> streamHandler);

        mux.onConnect();
        writes.clear();

        // Server SETTINGS without 0x9
        final WritableByteChannelMock w = new WritableByteChannelMock(256);
        final FrameOutputBuffer fob = new FrameOutputBuffer(16 * 1024);
        fob.write(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, ByteBuffer.allocate(0)), w);
        mux.onInput(ByteBuffer.wrap(w.toByteArray()));
        writes.clear(); // drop our ACK

        // Create local stream that will send Priority header
        final H2StreamChannel ch = mux.createChannel(1);
        final List<Header> reqHeaders = Arrays.asList(
                new BasicHeader(":method","GET"),
                new BasicHeader(":scheme","https"),
                new BasicHeader(":path","/"),
                new BasicHeader(":authority","example.test"),
                new BasicHeader(HttpHeaders.PRIORITY, "u=3")
        );
        mux.createStream(ch, new PriorityHeaderSender(ch, reqHeaders, true));

        mux.onOutput();

        final int total = writes.stream().mapToInt(a -> a.length).sum();
        final byte[] all = new byte[total]; int p = 0;
        for (final byte[] a : writes) { System.arraycopy(a, 0, all, p, a.length); p += a.length; }

        final List<FrameStub> frames = parseFrames(all);
        Assertions.assertThat(frames.stream().noneMatch(f -> f.type == FrameType.PRIORITY_UPDATE.getValue())).withFailMessage("PRIORITY_UPDATE must be suppressed when peer didn't send NO_RFC7540 (policy)").isTrue();
    }

    // 4) Continue emission when peer sends NO_RFC7540=1
    @Test
    void testPriorityUpdateContinuesAfterSettingsWithNoH2Equals1() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> { final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] c = new byte[b.remaining()]; b.get(c); writes.add(c); return c.length; });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.custom().build(),
                h2StreamListener, () -> streamHandler);

        mux.onConnect();
        writes.clear();

        // Server SETTINGS with 0x9 = 1
        final WritableByteChannelMock w = new WritableByteChannelMock(256);
        final FrameOutputBuffer fob = new FrameOutputBuffer(16 * 1024);
        final ByteBuffer pl = ByteBuffer.allocate(6);
        pl.putShort((short) 0x0009);
        pl.putInt(1);
        pl.flip();
        fob.write(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, pl), w);
        mux.onInput(ByteBuffer.wrap(w.toByteArray()));
        writes.clear(); // drop ACK

        final H2StreamChannel ch = mux.createChannel(1);
        final List<Header> reqHeaders = Arrays.asList(
                new BasicHeader(":method","GET"),
                new BasicHeader(":scheme","https"),
                new BasicHeader(":path","/"),
                new BasicHeader(":authority","example.test"),
                new BasicHeader(HttpHeaders.PRIORITY, "u=0,i")
        );
        mux.createStream(ch, new PriorityHeaderSender(ch, reqHeaders, true));

        mux.onOutput();

        final int total = writes.stream().mapToInt(a -> a.length).sum();
        final byte[] all = new byte[total]; int p = 0;
        for (final byte[] a : writes) { System.arraycopy(a, 0, all, p, a.length); p += a.length; }
        final List<FrameStub> frames = parseFrames(all);

        final int idxPriUpd = IntStream.range(0, frames.size())
                .filter(i -> frames.get(i).type == FrameType.PRIORITY_UPDATE.getValue() && frames.get(i).streamId == 0)
                .findFirst().orElse(-1);
        Assertions.assertThat(idxPriUpd >= 0).withFailMessage("PRIORITY_UPDATE should be emitted when NO_RFC7540=1").isTrue();
    }

    @Test
    void testStreamIdleTimeoutTriggersH2StreamTimeoutException() throws Exception {
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(invocation -> {
                    final ByteBuffer buffer = invocation.getArgument(0, ByteBuffer.class);
                    final int remaining = buffer.remaining();
                    buffer.position(buffer.limit());
                    return remaining;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = streamMultiplexer.createChannel(1);
        final H2Stream stream = streamMultiplexer.createStream(channel, streamHandler);

        stream.setTimeout(Timeout.of(1, TimeUnit.NANOSECONDS));
        stream.activate();

        streamMultiplexer.onOutput();

        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        final Exception cause = exceptionCaptor.getValue();
        Assertions.assertThat(cause).isInstanceOf(H2StreamTimeoutException.class);

        final H2StreamTimeoutException timeoutEx = (H2StreamTimeoutException) cause;
        Assertions.assertThat(timeoutEx.getStreamId()).isEqualTo(1);

        Assertions.assertThat(stream.isLocalClosed()).isTrue();
        Assertions.assertThat(stream.isClosed()).isTrue();

        Assertions.assertThat(timeoutEx.getMessage().contains("idle timeout")).isTrue();
        Assertions.assertThat(timeoutEx.getTimeout().toNanoseconds()).isEqualTo(1L);
        Assertions.assertThat(timeoutEx.getStreamId()).isEqualTo(1);

    }

    @Test
    void testResetIfExpiredResetsStreamPastDeadline() throws Exception {
        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = mux.createChannel(1);
        final H2Stream stream = mux.createStream(channel, streamHandler);

        stream.setTimeout(Timeout.ofMilliseconds(50));
        stream.activate();

        // Push last activity into the past so the timeout is definitely expired
        final Field lastActivityField = H2Stream.class.getDeclaredField("lastActivityNanos");
        lastActivityField.setAccessible(true);
        lastActivityField.set(stream, System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(100));

        Assertions.assertThat(mux.resetIfExpired(stream, System.nanoTime())).isTrue();

        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamTimeoutException.class);
        Assertions.assertThat(stream.isLocalClosed()).isTrue();
        Assertions.assertThat(stream.isClosed()).isTrue();
    }

    @Test
    void testResetIfExpiredIgnoresStreamBeforeDeadline() throws Exception {
        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = mux.createChannel(1);
        final H2Stream stream = mux.createStream(channel, streamHandler);

        stream.setTimeout(Timeout.ofMinutes(1));
        stream.activate();

        Assertions.assertThat(mux.resetIfExpired(stream, System.nanoTime())).isFalse();
        Assertions.assertThat(stream.isLocalClosed()).isFalse();

        Mockito.verify(streamHandler, Mockito.never()).failed(ArgumentMatchers.any());
    }

    @Test
    void testExpiredStreamResetOnInboundData() throws Exception {
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(invocation -> {
                    final ByteBuffer buffer = invocation.getArgument(0, ByteBuffer.class);
                    final int remaining = buffer.remaining();
                    buffer.position(buffer.limit());
                    return remaining;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        // Encode request headers
        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        // Send HEADERS (endHeaders=true, endStream=false) to create stream 1
        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1,
                ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, false);
        outBuffer.write(headerFrame, writableChannel);
        mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(false));
        Assertions.assertThat(headersCaptor.getValue().isEmpty()).isFalse();

        // Retrieve the stream and set a short timeout
        final Field streamsField = AbstractH2StreamMultiplexer.class.getDeclaredField("streams");
        streamsField.setAccessible(true);
        final H2Streams h2Streams = (H2Streams) streamsField.get(mux);
        final H2Stream stream = h2Streams.lookupValid(1);
        stream.setTimeout(Timeout.ofMilliseconds(50));

        // Push last activity into the past so the timeout is expired
        final Field lastActivityField = H2Stream.class.getDeclaredField("lastActivityNanos");
        lastActivityField.setAccessible(true);
        lastActivityField.set(stream, System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(100));

        // Send DATA frame for the expired stream
        writableChannel.reset();
        final RawFrame dataFrame = FRAME_FACTORY.createData(1,
                ByteBuffer.wrap("hello".getBytes(StandardCharsets.US_ASCII)), true);
        outBuffer.write(dataFrame, writableChannel);
        mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        // The handler must receive a timeout failure, not data
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamTimeoutException.class);
        Mockito.verify(streamHandler, Mockito.never()).consumeData(
                ArgumentMatchers.any(ByteBuffer.class), ArgumentMatchers.anyBoolean());

        // The frame must still count against the connection window, even though the stream
        // itself was reset: "hello" is 5 bytes.
        Mockito.verify(h2StreamListener).onInputFlowControl(
                ArgumentMatchers.any(), ArgumentMatchers.eq(0), ArgumentMatchers.eq(-5), ArgumentMatchers.anyInt());
    }

    @Test
    void testExpiredStreamResetOnInboundContinuation() throws Exception {
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(invocation -> {
                    final ByteBuffer buffer = invocation.getArgument(0, ByteBuffer.class);
                    final int remaining = buffer.remaining();
                    buffer.position(buffer.limit());
                    return remaining;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        // Encode request headers
        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(200);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "www.example.com"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        // Split encoded headers: first part in HEADERS, remainder in CONTINUATION
        final int split = headerBuf.length() / 2;
        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        // Send HEADERS (endHeaders=false, endStream=false) to create stream 1
        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(1,
                ByteBuffer.wrap(headerBuf.array(), 0, split), false, false);
        outBuffer.write(headerFrame, writableChannel);
        mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        // Stream created but consumeHeader not yet called (waiting for CONTINUATION)
        Mockito.verify(streamHandler, Mockito.never()).consumeHeader(
                ArgumentMatchers.anyList(), ArgumentMatchers.anyBoolean());

        // Retrieve the stream and set a short timeout
        final Field streamsField = AbstractH2StreamMultiplexer.class.getDeclaredField("streams");
        streamsField.setAccessible(true);
        final H2Streams h2Streams = (H2Streams) streamsField.get(mux);
        final H2Stream stream = h2Streams.lookupValid(1);
        stream.setTimeout(Timeout.ofMilliseconds(50));

        // Push last activity into the past so the timeout is expired
        final Field lastActivityField = H2Stream.class.getDeclaredField("lastActivityNanos");
        lastActivityField.setAccessible(true);
        lastActivityField.set(stream, System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(100));

        // Send CONTINUATION (endHeaders=true) for the expired stream
        writableChannel.reset();
        final RawFrame continuationFrame = FRAME_FACTORY.createContinuation(1,
                ByteBuffer.wrap(headerBuf.array(), split, headerBuf.length() - split), true);
        outBuffer.write(continuationFrame, writableChannel);
        mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));

        // The handler must receive a timeout failure, not header consumption
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamTimeoutException.class);
        Mockito.verify(streamHandler, Mockito.never()).consumeHeader(
                ArgumentMatchers.anyList(), ArgumentMatchers.anyBoolean());

        // The fragment carried END_HEADERS: the connection must not be left thinking a header
        // block is still open. An ordinary PING right after must not be treated as a protocol
        // violation.
        writableChannel.reset();
        final RawFrame pingFrame = FRAME_FACTORY.createPing(ByteBuffer.wrap(new byte[8]));
        outBuffer.write(pingFrame, writableChannel);
        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray())))
                .as("a stray CONTINUATION-in-progress flag must not reject the next ordinary frame")
                .doesNotThrowAnyException();

        // The connection's HPACK decoder must also still be in sync: a fresh HEADERS block on a
        // different stream must still decode correctly.
        final ByteArrayBuffer nextHeaderBuf = new ByteArrayBuffer(200);
        encoder.encodeHeaders(nextHeaderBuf, headers, h2Config.isCompressionEnabled());
        writableChannel.reset();
        final RawFrame nextHeaderFrame = FRAME_FACTORY.createHeaders(3,
                ByteBuffer.wrap(nextHeaderBuf.array(), 0, nextHeaderBuf.length()), true, false);
        outBuffer.write(nextHeaderFrame, writableChannel);
        mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()));
        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(false));
        Assertions.assertThat(headersCaptor.getValue()).isNotEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, H2Stream> getStreamMap(final AbstractH2StreamMultiplexer mux) throws Exception {
        final Field streamsField = AbstractH2StreamMultiplexer.class.getDeclaredField("streams");
        streamsField.setAccessible(true);
        final H2Streams h2Streams = (H2Streams) streamsField.get(mux);
        final Field streamMapField = H2Streams.class.getDeclaredField("streamMap");
        streamMapField.setAccessible(true);
        return (Map<Integer, H2Stream>) streamMapField.get(h2Streams);
    }

    private static void setConnOutputWindow(final AbstractH2StreamMultiplexer mux, final int value) throws Exception {
        final Field connOutputWindowField = AbstractH2StreamMultiplexer.class.getDeclaredField("connOutputWindow");
        connOutputWindowField.setAccessible(true);
        ((AtomicInteger) connOutputWindowField.get(mux)).set(value);
    }

    @Test
    void testClosedStreamIsPurgedEvenWhenConnectionOutputWindowIsExhausted() throws Exception {
        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);
        completeSettingsHandshake(mux);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(128);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/empty"),
                new BasicHeader(":authority", "example.test"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        // A bodiless request: END_STREAM on HEADERS closes the remote side immediately.
        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(
                1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        mux.onInput(ByteBuffer.wrap(encodeFrame(headerFrame)));
        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(true));

        final H2Stream stream = getStreamMap(mux).get(1);

        // The application sent a bodiless response: the local side is also closed now, with
        // nothing left for the stream to produce. Simulate that directly, exactly as a real
        // response with no entity would (see ServerH2StreamHandler#commitResponse).
        final Field channelField = H2Stream.class.getDeclaredField("channel");
        channelField.setAccessible(true);
        ((H2StreamChannel) channelField.get(stream)).markLocalClosed();

        // Pin the connection output window at zero, exactly as a peer that takes response DATA
        // on other streams but never sends a connection-level WINDOW_UPDATE would. Settings are
        // already ACKED above, so the window is the only reason produceOutput() would be skipped.
        setConnOutputWindow(mux, 0);

        mux.onOutput();

        // The stream owed the peer nothing and has been closed on both sides; it must be purged
        // regardless of the exhausted connection output window, which only constrains streams
        // that still have DATA to produce.
        Assertions.assertThat(getStreamMap(mux))
                .as("closed stream with no pending output must not survive onOutput() just because the connection output window is exhausted")
                .doesNotContainKey(1);
        Mockito.verify(streamHandler).releaseResources();
    }

    @Test
    void testStreamClosedDuringProduceOutputIsPurgedInTheSamePass() throws Exception {
        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);
        completeSettingsHandshake(mux);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(128);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "example.test"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(
                1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        mux.onInput(ByteBuffer.wrap(encodeFrame(headerFrame)));

        final H2Stream stream = getStreamMap(mux).get(1);
        final Field channelField = H2Stream.class.getDeclaredField("channel");
        channelField.setAccessible(true);
        final H2StreamChannel channel = (H2StreamChannel) channelField.get(stream);

        // The handler closes the stream's output from inside produceOutput() itself, exactly as
        // a real streaming response ends -- the ordering fix must purge it in the SAME onOutput()
        // pass, not only on some later call. Window stays open: nothing here depends on it.
        Mockito.doAnswer(invocation -> {
            channel.endStream();
            return null;
        }).when(streamHandler).produceOutput();

        mux.onOutput();

        Assertions.assertThat(getStreamMap(mux))
                .as("a stream closed inside produceOutput() must be purged within the same onOutput() pass, not deferred to a later one")
                .doesNotContainKey(1);
        Mockito.verify(streamHandler).releaseResources();
    }

    @Test
    void testStreamClosedDuringProduceOutputIsReleasedBeforeGracefulShutdownCompletes() throws Exception {
        final H2Config h2Config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);
        completeSettingsHandshake(mux);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(128);
        final HPackEncoder encoder = new HPackEncoder(h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "example.test"));
        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final RawFrame headerFrame = FRAME_FACTORY.createHeaders(
                1, ByteBuffer.wrap(headerBuf.array(), 0, headerBuf.length()), true, true);
        mux.onInput(ByteBuffer.wrap(encodeFrame(headerFrame)));

        final H2Stream stream = getStreamMap(mux).get(1);
        final Field channelField = H2Stream.class.getDeclaredField("channel");
        channelField.setAccessible(true);
        final H2StreamChannel channel = (H2StreamChannel) channelField.get(stream);

        Mockito.doAnswer(invocation -> {
            channel.endStream();
            return null;
        }).when(streamHandler).produceOutput();

        final Field connStateField = AbstractH2StreamMultiplexer.class.getDeclaredField("connState");
        connStateField.setAccessible(true);
        connStateField.set(mux, AbstractH2StreamMultiplexer.ConnectionHandshake.GRACEFUL_SHUTDOWN);

        mux.onOutput();

        // If the purge ran before produceOutput() closed the stream, the graceful-shutdown block
        // (which drops the stream from the table without releasing it) would see it first, and
        // the handler would never be released. Must still be released in this one pass.
        Mockito.verify(streamHandler).releaseResources();
    }

    @Test
    void testOutboundTrailersWithPseudoHeaderRejected() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        final List<Header> trailers = Arrays.asList(
                new BasicHeader(":status", "200"));

        Assertions.assertThatThrownBy(() ->
                        channel.endStream(trailers))
                .isInstanceOf(H2ConnectionException.class);
    }

    @Test
    void testOutboundTrailerNamesConvertedToLowerCase() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        channel.endStream(Collections.singletonList(new BasicHeader("X-Checksum", "AbC", true)));

        Mockito.verify(h2StreamListener).onHeaderOutput(
                ArgumentMatchers.any(), ArgumentMatchers.eq(1), headersCaptor.capture());
        Assertions.assertThat(headersCaptor.getValue()).hasSize(1);
        final Header trailer = headersCaptor.getValue().get(0);
        Assertions.assertThat(trailer.getName()).isEqualTo("x-checksum");
        Assertions.assertThat(trailer.getValue()).isEqualTo("AbC");
        Assertions.assertThat(trailer.isSensitive()).isTrue();
    }

    @Test
    void testInputUnknownFrameTypeIgnored() throws Exception {
        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(1024);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        // 0x0a is not a defined HTTP/2 core frame type in FrameType enum (extension / unknown)
        final RawFrame unknownFrame = new RawFrame(0x0a, 0, 0, ByteBuffer.allocate(0));
        outBuffer.write(unknownFrame, writableChannel);

        final AbstractH2StreamMultiplexer streamMultiplexer = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        Assertions.assertThatCode(() -> streamMultiplexer.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).doesNotThrowAnyException();
    }

    // RFC 9113 section 6.8: the server first announces the maximum stream ID,
    // then waits for an RTT probe ACK before sending the actual last-stream-id.
    @Test
    void testServerGracefulShutdownSendsTwoGoAwayFrames() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer buffer = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[buffer.remaining()];
                    buffer.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final Timeout socketTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(socketTimeout);

        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT,
                h2StreamListener, () -> streamHandler);
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();
        final List<FrameStub> firstFrames = parseFrames(concat(writes));
        final List<FrameStub> firstGoAway = firstFrames.stream().filter(FrameStub::isGoAway)
                .collect(java.util.stream.Collectors.toList());
        Assertions.assertThat(firstGoAway.size()).isEqualTo(1);
        Assertions.assertThat(ByteBuffer.wrap(firstGoAway.get(0).payload).getInt() & Integer.MAX_VALUE)
                .isEqualTo(Integer.MAX_VALUE);
        final FrameStub ping = firstFrames.stream().filter(f -> f.isPing() && !f.isAck())
                .findFirst().orElseThrow(AssertionError::new);
        Assertions.assertThat(mux.isOpen()).withFailMessage("Server must accept in-flight streams until RTT barrier").isTrue();
        // The session timeout is the only timer available to bound the probe.
        Mockito.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(Timeout.ofSeconds(1)));
        Mockito.verify(protocolIOSession, Mockito.never()).setSocketTimeout(ArgumentMatchers.eq(socketTimeout));

        // Simulate an in-flight peer stream reaching the server after the first GOAWAY.
        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        feedFrame(mux, new RawFrame(FrameType.PING.getValue(), FrameFlag.ACK.getValue(),
                0, ByteBuffer.wrap(ping.payload)));
        mux.onOutput();
        final List<FrameStub> finalGoAway = parseFrames(concat(writes)).stream()
                .filter(FrameStub::isGoAway).collect(java.util.stream.Collectors.toList());
        Assertions.assertThat(finalGoAway.size()).isEqualTo(2);
        Assertions.assertThat(ByteBuffer.wrap(finalGoAway.get(1).payload).getInt() & Integer.MAX_VALUE)
                .isEqualTo(1);
        Assertions.assertThat(mux.isOpen()).isFalse();
        Mockito.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(socketTimeout));
    }

    @Test
    void testClientGracefulShutdownStillUsesSingleGoAway() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer buffer = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[buffer.remaining()];
                    buffer.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);

        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT,
                h2StreamListener, () -> streamHandler);
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();
        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().filter(FrameStub::isGoAway).count()).isEqualTo(1);
        Assertions.assertThat(frames.stream().anyMatch(f -> f.isPing() && !f.isAck())).isFalse();
    }

    @Test
    void testServerGracefulShutdownDeadlineOnOutputSendsFinalGoAway() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer buffer = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[buffer.remaining()];
                    buffer.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final Timeout socketTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(socketTimeout);
        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT,
                h2StreamListener, () -> streamHandler, null, Timeout.ofNanoseconds(1));
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();
        final H2Stream active = mux.createStream(mux.createChannel(1), streamHandler);
        Assertions.assertThat(active.isActive()).isTrue();
        // An I/O event past the monotonic deadline ends the probe even though
        // the shortened session timeout has not fired.
        mux.onOutput();

        final List<FrameStub> goAways = parseFrames(concat(writes)).stream()
                .filter(FrameStub::isGoAway)
                .collect(java.util.stream.Collectors.toList());
        Assertions.assertThat(goAways.size()).isEqualTo(2);
        Assertions.assertThat(ByteBuffer.wrap(goAways.get(0).payload).getInt() & Integer.MAX_VALUE)
                .isEqualTo(Integer.MAX_VALUE);
        Assertions.assertThat(ByteBuffer.wrap(goAways.get(1).payload).getInt() & Integer.MAX_VALUE)
                .isEqualTo(1);
        Assertions.assertThat(active.isActive()).withFailMessage("Accepted requests must survive probe expiry").isTrue();
        Assertions.assertThat(mux.isOpen()).isFalse();
        final InOrder inOrder = Mockito.inOrder(protocolIOSession);
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(Timeout.ofNanoseconds(1)));
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(socketTimeout));
    }

    @Test
    void testServerGracefulShutdownInvalidPingAckDoesNotComplete() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer buffer = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[buffer.remaining()];
                    buffer.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);

        final H2StreamMultiplexerImpl mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT,
                h2StreamListener, () -> streamHandler);
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();
        final H2Stream active = mux.createStream(mux.createChannel(1), streamHandler);
        feedFrame(mux, new RawFrame(FrameType.PING.getValue(), FrameFlag.ACK.getValue(),
                0, ByteBuffer.wrap(new byte[8])));
        mux.onOutput();
        Assertions.assertThat(parseFrames(concat(writes)).stream()
                .filter(FrameStub::isGoAway).count())
                .withFailMessage("Wrong ACK must not finish the GOAWAY exchange before the deadline").isEqualTo(1L);
        Assertions.assertThat(mux.isOpen()).isTrue();
        Assertions.assertThat(active.isActive()).isTrue();
        // The probe is still pending, so the shortened session timeout stays in place.
        Mockito.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(Timeout.ofSeconds(1)));
        Mockito.verify(protocolIOSession, Mockito.times(1)).setSocketTimeout(ArgumentMatchers.any());
    }

    // A silent peer generates no I/O events. Expiry of the shortened session timeout ends the probe.
    @Test
    void testServerGracefulShutdownProbeTimeoutSendsFinalGoAway() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final Timeout socketTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(socketTimeout);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.ofSeconds(5));
        mux.onConnect();
        completeSettingsHandshake(mux);

        mux.onOutput();
        final H2Stream active = mux.createStream(mux.createChannel(1), streamHandler);
        writes.clear();
        mux.onTimeout(Timeout.ofSeconds(1));

        final List<FrameStub> goAways = goAways(writes);
        Assertions.assertThat(goAways.size()).isEqualTo(1);
        Assertions.assertThat(goAwayLastStreamId(goAways.get(0))).isEqualTo(1);
        Assertions.assertThat(goAwayErrorCode(goAways.get(0))).isEqualTo(H2Error.NO_ERROR.getCode());
        Assertions.assertThat(goAwayDebugData(goAways.get(0))).isEqualTo("Graceful shutdown");
        Assertions.assertThat(active.isActive()).withFailMessage("Accepted requests must survive probe expiry").isTrue();
        Mockito.verify(streamHandler, Mockito.never()).failed(ArgumentMatchers.any());
        Assertions.assertThat(mux.isOpen()).isFalse();
        final InOrder inOrder = Mockito.inOrder(protocolIOSession);
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(Timeout.ofSeconds(1)));
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(socketTimeout));
    }

    @Test
    void testServerGracefulShutdownProbeTimeoutClosesIdleConnection() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.ofSeconds(5));
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();
        mux.onTimeout(Timeout.ofSeconds(1));
        mux.onOutput();

        final List<FrameStub> goAways = goAways(writes);
        Assertions.assertThat(goAways.size()).isEqualTo(2);
        Assertions.assertThat(goAwayLastStreamId(goAways.get(0))).isEqualTo(Integer.MAX_VALUE);
        Assertions.assertThat(goAwayLastStreamId(goAways.get(1))).isEqualTo(0);
        // An inactivity-timeout GOAWAY also uses NO_ERROR; only the debug data tells it apart
        // from the probe-expiry GOAWAY this test is meant to guard.
        Assertions.assertThat(goAwayDebugData(goAways.get(1))).isEqualTo("Graceful shutdown");
        Mockito.verify(protocolIOSession).close();
    }

    // The peer may not have acknowledged local SETTINGS yet. Probe expiry is still not an error.
    @Test
    void testServerGracefulShutdownProbeTimeoutBeforeSettingsAck() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.ofSeconds(5));
        mux.onConnect();
        feedFrame(mux, FRAME_FACTORY.createSettings(new H2Setting[] {
                new H2Setting(H2Param.MAX_FRAME_SIZE, FrameConsts.MIN_FRAME_SIZE)
        }));

        mux.onOutput();
        writes.clear();
        mux.onTimeout(Timeout.ofSeconds(1));

        final List<FrameStub> goAways = goAways(writes);
        Assertions.assertThat(goAways.size()).isEqualTo(1);
        Assertions.assertThat(goAwayErrorCode(goAways.get(0))).isEqualTo(H2Error.NO_ERROR.getCode());
        Assertions.assertThat(goAwayDebugData(goAways.get(0))).isEqualTo("Graceful shutdown");
    }

    @Test
    void testServerGracefulShutdownInactivityTimeoutAfterProbeFailsStreams() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final Timeout socketTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(socketTimeout);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.ofSeconds(5));
        mux.onConnect();
        completeSettingsHandshake(mux);

        mux.onOutput();
        final H2Stream active = mux.createStream(mux.createChannel(1), streamHandler);
        mux.onTimeout(Timeout.ofSeconds(1));
        Assertions.assertThat(active.isActive()).isTrue();
        writes.clear();

        // With the probe over the session timeout has its usual meaning again.
        mux.onTimeout(socketTimeout);

        final List<FrameStub> goAways = goAways(writes);
        Assertions.assertThat(goAways.size()).isEqualTo(1);
        Assertions.assertThat(goAwayDebugData(goAways.get(0))).startsWith("Timeout due to inactivity");
        Mockito.verify(streamHandler, Mockito.atLeastOnce()).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamResetException.class);
    }

    // Without a PING ACK timeout the probe is unbounded and the session timeout is left alone.
    @Test
    void testServerGracefulShutdownWithoutPingAckTimeoutKeepsSocketTimeout() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL, null);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.DISABLED);
        mux.onConnect();
        completeSettingsHandshake(mux);

        mux.onOutput();
        mux.createStream(mux.createChannel(1), streamHandler);
        writes.clear();
        mux.onTimeout(Timeout.ofSeconds(30));

        final List<FrameStub> goAways = goAways(writes);
        Assertions.assertThat(goAways.size()).isEqualTo(1);
        Assertions.assertThat(goAwayDebugData(goAways.get(0))).startsWith("Timeout due to inactivity");
        Mockito.verify(streamHandler, Mockito.atLeastOnce()).failed(ArgumentMatchers.any());
        Assertions.assertThat(mux.isOpen()).isFalse();
        Mockito.verify(protocolIOSession, Mockito.never()).setSocketTimeout(ArgumentMatchers.any());
    }

    @Test
    void testServerGracefulShutdownImmediateShutdownRestoresSocketTimeout() throws Exception {
        final List<byte[]> writes = captureWrites();
        Mockito.when(protocolIOSession.poll()).thenReturn(
                org.apache.hc.core5.http.nio.command.ShutdownCommand.GRACEFUL,
                org.apache.hc.core5.http.nio.command.ShutdownCommand.IMMEDIATE,
                null);
        final Timeout socketTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(socketTimeout);
        final H2StreamMultiplexerImpl mux = newServerMux(Timeout.ofSeconds(5));
        mux.onConnect();
        completeSettingsHandshake(mux);
        writes.clear();

        mux.onOutput();

        Assertions.assertThat(goAways(writes).size()).isEqualTo(1);
        final InOrder inOrder = Mockito.inOrder(protocolIOSession);
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(Timeout.ofSeconds(1)));
        inOrder.verify(protocolIOSession).setSocketTimeout(ArgumentMatchers.eq(socketTimeout));
        Mockito.verify(protocolIOSession).close();
    }

    private List<byte[]> captureWrites() throws IOException {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer buffer = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[buffer.remaining()];
                    buffer.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        return writes;
    }

    private H2StreamMultiplexerImpl newServerMux(final Timeout pingAckTimeout) {
        return new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT,
                h2StreamListener, () -> streamHandler, null, pingAckTimeout);
    }

    private static List<FrameStub> goAways(final List<byte[]> writes) {
        return parseFrames(concat(writes)).stream()
                .filter(FrameStub::isGoAway)
                .collect(java.util.stream.Collectors.toList());
    }

    private static int goAwayLastStreamId(final FrameStub goAway) {
        return ByteBuffer.wrap(goAway.payload).getInt() & Integer.MAX_VALUE;
    }

    private static int goAwayErrorCode(final FrameStub goAway) {
        return ByteBuffer.wrap(goAway.payload).getInt(4);
    }

    private static String goAwayDebugData(final FrameStub goAway) {
        return new String(goAway.payload, 8, goAway.payload.length - 8, StandardCharsets.US_ASCII);
    }

    private static byte[] encodeFrame(final RawFrame frame) throws IOException {
        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(256);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);
        outBuffer.write(frame, writableChannel);
        return writableChannel.toByteArray();
    }

    private static void feedFrame(final AbstractH2StreamMultiplexer mux, final RawFrame frame) throws Exception {
        mux.onInput(ByteBuffer.wrap(encodeFrame(frame)));
    }

    private static void completeSettingsHandshake(final AbstractH2StreamMultiplexer mux) throws Exception {
        // Remote SETTINGS (non-ACK) -> mux replies with SETTINGS ACK and marks remoteSettingState ACKED
        final RawFrame remoteSettings = FRAME_FACTORY.createSettings(new H2Setting[] {
                new H2Setting(H2Param.MAX_FRAME_SIZE, FrameConsts.MIN_FRAME_SIZE)
        });
        feedFrame(mux, remoteSettings);

        // Remote ACK of our SETTINGS -> localSettingState ACKED
        feedFrame(mux, new RawFrame(FrameType.SETTINGS.getValue(), FrameFlag.ACK.getValue(), 0, null));
    }

    private static final class FrameStub {
        final int type;
        final int flags;
        final int streamId;
        final byte[] payload;

        FrameStub(final int type, final int flags, final int streamId, final byte[] payload) {
            this.type = type;
            this.flags = flags;
            this.streamId = streamId;
            this.payload = payload;
        }

        boolean isPing() {
            return type == FrameType.PING.getValue();
        }

        boolean isGoAway() {
            return type == FrameType.GOAWAY.getValue();
        }

        boolean isAck() {
            return (flags & FrameFlag.ACK.getValue()) != 0;
        }
    }

    private static List<FrameStub> parseFrames(final byte[] all) {
        final List<FrameStub> out = new ArrayList<>();
        int p = 0;
        while (p + 9 <= all.length) {
            final int len = ((all[p] & 0xff) << 16) | ((all[p + 1] & 0xff) << 8) | (all[p + 2] & 0xff);
            final int type = all[p + 3] & 0xff;
            final int flags = all[p + 4] & 0xff;
            final int sid = ((all[p + 5] & 0x7f) << 24) | ((all[p + 6] & 0xff) << 16)
                    | ((all[p + 7] & 0xff) << 8) | (all[p + 8] & 0xff);
            p += 9;
            if (p + len > all.length) {
                break;
            }
            final byte[] payload = new byte[len];
            System.arraycopy(all, p, payload, 0, len);
            out.add(new FrameStub(type, flags, sid, payload));
            p += len;
        }
        return out;
    }

    private static byte[] concat(final List<byte[]> writes) {
        final int total = writes.stream().mapToInt(a -> a.length).sum();
        final byte[] all = new byte[total];
        int p = 0;
        for (final byte[] a : writes) {
            System.arraycopy(a, 0, all, p, a.length);
            p += a.length;
        }
        return all;
    }


    @Test
    void testKeepAliveNotActiveBeforeSettingsHandshake() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final Timeout idleTime = Timeout.ofMilliseconds(5);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                idleTime);

        mux.onConnect();
        writes.clear();

        // BEFORE SETTINGS handshake is fully ACKed, keepalive must NOT run
        mux.onTimeout(idleTime);

        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().noneMatch(FrameStub::isPing)).withFailMessage("Must not emit PING before handshake").isTrue();
        Assertions.assertThat(frames.stream().anyMatch(FrameStub::isGoAway)).withFailMessage("Default timeout path must emit GOAWAY").isTrue();
    }

    @Test
    void testValidateAfterInactivityDoesNotArmSocketTimeoutOnHandshake() throws Exception {
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class))).thenReturn(0);

        final Timeout validateAfterInactivity = Timeout.ofMilliseconds(50);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                validateAfterInactivity);

        mux.onConnect();
        completeSettingsHandshake(mux);

        Mockito.verify(protocolIOSession, Mockito.never()).setSocketTimeout(ArgumentMatchers.eq(validateAfterInactivity));
    }

    @Test
    void testValidateAfterInactivitySendsPingAndSetsAckTimeout() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        Mockito.when(protocolIOSession.hasCommands()).thenReturn(true);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(Timeout.ofSeconds(30));

        final Timeout validateAfterInactivity = Timeout.ofMilliseconds(1);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                validateAfterInactivity);

        mux.onConnect();
        completeSettingsHandshake(mux);

        writes.clear();
        makeMuxIdle(mux, validateAfterInactivity);

        mux.onOutput(); // <-- TRIGGER

        Mockito.verify(protocolIOSession, Mockito.atLeastOnce())
                .setSocketTimeout(ArgumentMatchers.eq(Timeout.ofSeconds(5)));

        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().anyMatch(f -> f.isPing() && !f.isAck())).withFailMessage("Must emit pre-flight PING").isTrue();
        Assertions.assertThat(mux.isOpen()).isTrue();
    }

    @Test
    void testValidateAfterInactivityPingAckRestoresPreviousTimeout() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        Mockito.when(protocolIOSession.hasCommands()).thenReturn(true);
        final Timeout previousTimeout = Timeout.ofSeconds(30);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(previousTimeout);

        final Timeout validateAfterInactivity = Timeout.ofMilliseconds(1);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                validateAfterInactivity);

        mux.onConnect();
        completeSettingsHandshake(mux);

        writes.clear();
        makeMuxIdle(mux, validateAfterInactivity);

        mux.onOutput(); // emits PING

        final List<FrameStub> frames = parseFrames(concat(writes));
        final FrameStub ping = frames.stream().filter(f -> f.isPing() && !f.isAck()).findFirst().orElse(null);
        Assertions.assertThat(ping).withFailMessage("Expected a pre-flight PING frame").isNotNull();
        Assertions.assertThat(ping.payload.length).isEqualTo(8);

        final RawFrame pingAck = new RawFrame(
                FrameType.PING.getValue(),
                FrameFlag.ACK.getValue(),
                0,
                ByteBuffer.wrap(ping.payload));

        feedFrame(mux, pingAck);

        Mockito.verify(protocolIOSession, Mockito.atLeastOnce()).setSocketTimeout(ArgumentMatchers.eq(previousTimeout));
    }

    @Test
    void testValidateAfterInactivityUsesConfiguredPingAckTimeout() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        Mockito.when(protocolIOSession.hasCommands()).thenReturn(true);
        Mockito.when(protocolIOSession.getSocketTimeout()).thenReturn(Timeout.ofSeconds(30));

        final Timeout customPingAckTimeout = Timeout.ofSeconds(15);
        final H2Config h2Config = H2Config.custom()
                .build();
        final Timeout validateAfterInactivity = Timeout.ofMilliseconds(1);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, h2Config, h2StreamListener, () -> streamHandler,
                validateAfterInactivity, customPingAckTimeout);

        mux.onConnect();
        completeSettingsHandshake(mux);

        writes.clear();
        makeMuxIdle(mux, validateAfterInactivity);

        mux.onOutput();

        Mockito.verify(protocolIOSession, Mockito.atLeastOnce())
                .setSocketTimeout(ArgumentMatchers.eq(customPingAckTimeout));

        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().anyMatch(f -> f.isPing() && !f.isAck())).withFailMessage("Must emit pre-flight PING").isTrue();
    }

    @Test
    void testKeepAliveAckTimeoutShutsDownAndFailsStreams() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final Timeout idleTime = Timeout.ofMilliseconds(5);
        final Timeout ackTimeout = Timeout.ofSeconds(5);

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                idleTime);

        mux.onConnect();
        completeSettingsHandshake(mux);

        // Ensure at least one live stream to be failed
        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        writes.clear();
        Thread.sleep(idleTime.toMilliseconds() + 10);
        mux.onTimeout(idleTime); // send PING, awaiting ACK
        writes.clear();

        // No ACK arrives -> next timeout closes via keepalive path (GOAWAY + fail streams)
        mux.onTimeout(ackTimeout);

        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().anyMatch(FrameStub::isGoAway)).withFailMessage("Must emit GOAWAY on ping ACK timeout").isTrue();

        Mockito.verify(streamHandler, Mockito.atLeastOnce()).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamResetException.class);

        Assertions.assertThat(mux.isOpen()).withFailMessage("Connection must not be open after keepalive shutdown").isFalse();
    }

    @Test
    void testKeepAliveDisabledNeverEmitsPing() throws Exception {
        final List<byte[]> writes = new ArrayList<>();
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(inv -> {
                    final ByteBuffer b = inv.getArgument(0, ByteBuffer.class);
                    final byte[] copy = new byte[b.remaining()];
                    b.get(copy);
                    writes.add(copy);
                    return copy.length;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD,
                httpProcessor, CharCodingConfig.DEFAULT, H2Config.DEFAULT, h2StreamListener, () -> streamHandler,
                Timeout.DISABLED);

        mux.onConnect();
        writes.clear();

        mux.onTimeout(Timeout.ofMilliseconds(1));

        final List<FrameStub> frames = parseFrames(concat(writes));
        Assertions.assertThat(frames.stream().noneMatch(FrameStub::isPing)).withFailMessage("Disabled policy must never emit PING").isTrue();
    }

    private static long getValidateAfterInactivityGranularityMillis() throws Exception {
        final Field field = AbstractH2StreamMultiplexer.class.getDeclaredField("VALIDATE_AFTER_INACTIVITY_GRANULARITY_MILLIS");
        field.setAccessible(true);
        return field.getLong(null);
    }

    private static void setLastActivityTime(final AbstractH2StreamMultiplexer mux, final long millis) throws Exception {
        final Field field = AbstractH2StreamMultiplexer.class.getDeclaredField("lastActivityTime");
        field.setAccessible(true);
        field.setLong(mux, millis);
    }

    private static void makeMuxIdle(final AbstractH2StreamMultiplexer mux, final Timeout validateAfterInactivity) throws Exception {
        final long granularityMillis = getValidateAfterInactivityGranularityMillis();
        final long configuredMillis = validateAfterInactivity != null ? validateAfterInactivity.toMilliseconds() : 0;
        final long effectiveMillis = configuredMillis > 0 ? Math.max(configuredMillis, granularityMillis) : 0;
        setLastActivityTime(mux, System.currentTimeMillis() - effectiveMillis - 10);
    }

    @Test
    void testHpackDecodeFailureInHeadersCausesConnectionCompressionError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD, // peer-initiated streams are EVEN (e.g. 2)
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(256);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        // Invalid HPACK: indexed header field representation with index = 0 (illegal).
        final byte[] invalidHeaderBlock = new byte[] { (byte) 0x80 };

        final RawFrame headersFrame = FRAME_FACTORY.createHeaders(
                2,
                ByteBuffer.wrap(invalidHeaderBlock),
                true,   // END_HEADERS
                false);

        outBuffer.write(headersFrame, writableChannel);

        final H2ConnectionException exception = Assertions.assertThatThrownBy(() ->
                mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(exception.getCode())).isEqualTo(H2Error.COMPRESSION_ERROR);

        // Must not be delegated to stream-level handlers.
        Mockito.verify(streamHandler, Mockito.never())
                .consumeHeader(ArgumentMatchers.anyList(), ArgumentMatchers.anyBoolean());
        Mockito.verify(streamHandler, Mockito.never())
                .handle(ArgumentMatchers.any(HttpException.class), ArgumentMatchers.anyBoolean());
        Mockito.verify(streamHandler, Mockito.never())
                .failed(ArgumentMatchers.any(Exception.class));
    }

    @Test
    void testHpackDecodeFailureInPushPromiseCausesConnectionCompressionError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().setPushEnabled(true).build(),
                h2StreamListener,
                () -> streamHandler);

        // Create an existing local stream (client-initiated, odd) that can receive PUSH_PROMISE.
        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        final ByteBuffer payload = ByteBuffer.allocate(5);
        payload.putInt(2);          // promised stream id (peer/server uses even)
    }

    @Test
    void testHpackExceptionInHeadersMappedToConnectionCompressionError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final WritableByteChannelMock writableChannel = new WritableByteChannelMock(256);
        final FrameOutputBuffer outBuffer = new FrameOutputBuffer(16 * 1024);

        // HPACK: literal header field with incremental indexing (0x40), "new name".
        // Next byte is the name string length (here: 10), but we provide no bytes -> truncated.
        // This should throw HPackException.
        final byte[] invalidHeaderBlock = new byte[] { (byte) 0x40, (byte) 0x0a };

        final RawFrame headersFrame = FRAME_FACTORY.createHeaders(
                2,
                ByteBuffer.wrap(invalidHeaderBlock),
                true,   // END_HEADERS
                false);

        outBuffer.write(headersFrame, writableChannel);

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                mux.onInput(ByteBuffer.wrap(writableChannel.toByteArray()))).isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.COMPRESSION_ERROR);
        Assertions.assertThat(ex.getCause()).isInstanceOf(HPackException.class);

        // Must not be handled at stream level
        Mockito.verify(streamHandler, Mockito.never())
                .consumeHeader(ArgumentMatchers.anyList(), ArgumentMatchers.anyBoolean());
        Mockito.verify(streamHandler, Mockito.never())
                .handle(ArgumentMatchers.any(HttpException.class), ArgumentMatchers.anyBoolean());
        Mockito.verify(streamHandler, Mockito.never())
                .failed(ArgumentMatchers.any(Exception.class));
    }


    @Test
    void testInputSettingsAckWithNonEmptyPayloadRejected() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        // SETTINGS (0x04), ACK (0x01), streamId=0, length=6 (INVALID for ACK)
        // payload is one dummy setting (content irrelevant)
        final byte[] bytes = new byte[] {
                0x00, 0x00, 0x06,       // length = 6
                0x04,                   // type = SETTINGS
                0x01,                   // flags = ACK
                0x00, 0x00, 0x00, 0x00, // stream id = 0
                0x00, 0x01,             // setting id
                0x00, 0x00, 0x00, 0x01  // setting value
        };

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(bytes)))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.FRAME_SIZE_ERROR);
    }

    @Test
    void testWindowUpdateReservedBitIgnored() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final ByteBuffer payload = ByteBuffer.allocate(4);
        payload.putInt(0x80000001);
        payload.flip();

        final RawFrame windowUpdate = new RawFrame(FrameType.WINDOW_UPDATE.getValue(), 0, 0, payload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(windowUpdate)))).doesNotThrowAnyException();
    }

    @Test
    void testPingReservedBitInStreamIdIgnored() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final ByteBuffer payload = ByteBuffer.wrap(new byte[8]);
        final RawFrame ping = new RawFrame(FrameType.PING.getValue(), 0, 0x80000000, payload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(ping)))).doesNotThrowAnyException();
    }

    @Test
    void testPushPromiseReservedBitInPromisedStreamIdIgnored() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setPushEnabled(true)
                .build();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel s1 = mux.createChannel(1);
        mux.createStream(s1, streamHandler);

        final ByteArrayBuffer hbuf = new ByteArrayBuffer(256);
        final HPackEncoder encoder = new HPackEncoder(
                H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> reqHeaders = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(":path", "/pushed"));

        encoder.encodeHeaders(hbuf, reqHeaders, h2Config.isCompressionEnabled());

        final ByteBuffer payload = ByteBuffer.allocate(4 + hbuf.length());
        payload.putInt(0x80000002);
        payload.put(hbuf.array(), 0, hbuf.length());
        payload.flip();

        final RawFrame pp = new RawFrame(
                FrameType.PUSH_PROMISE.getValue(),
                FrameFlag.END_HEADERS.getValue(),
                1,
                payload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(pp)))).doesNotThrowAnyException();

        Mockito.verify(h2StreamListener).onHeaderInput(
                ArgumentMatchers.same(mux),
                ArgumentMatchers.eq(2),
                ArgumentMatchers.anyList());

        Mockito.verify(streamHandler).consumePromise(ArgumentMatchers.anyList());
    }

    @Test
    void testGoAwayReservedBitInLastStreamIdIgnored() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final H2StreamHandler stream1Handler = Mockito.mock(H2StreamHandler.class);
        final H2StreamHandler stream3Handler = Mockito.mock(H2StreamHandler.class);
        final H2StreamHandler stream5Handler = Mockito.mock(H2StreamHandler.class);
        mux.createStream(mux.createChannel(1), stream1Handler);
        mux.createStream(mux.createChannel(3), stream3Handler);
        mux.createStream(mux.createChannel(5), stream5Handler);

        final ByteBuffer goAwayPayload = ByteBuffer.allocate(8);
        goAwayPayload.putInt(0x80000003); // reserved bit set, last-stream-id = 3
        goAwayPayload.putInt(H2Error.NO_ERROR.getCode());
        goAwayPayload.flip();
        final RawFrame goAway = new RawFrame(FrameType.GOAWAY.getValue(), 0, 0, goAwayPayload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(goAway)))).doesNotThrowAnyException();

        Mockito.verify(stream1Handler, Mockito.never()).failed(ArgumentMatchers.any(Exception.class));
        Mockito.verify(stream3Handler, Mockito.never()).failed(ArgumentMatchers.any(Exception.class));
        Mockito.verify(stream5Handler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(org.apache.hc.core5.http.RequestNotExecutedException.class);
    }

    @Test
    void testWindowUpdateZeroIncrementOnConnectionIsConnectionError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final ByteBuffer payload = ByteBuffer.allocate(4);
        payload.putInt(0);
        payload.flip();

        final RawFrame windowUpdate = new RawFrame(FrameType.WINDOW_UPDATE.getValue(), 0, 0, payload);

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(windowUpdate))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
    }

    @Test
    void testWindowUpdateZeroIncrementOnStreamIsStreamError() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel channel = mux.createChannel(1);
        mux.createStream(channel, streamHandler);

        final ByteBuffer payload = ByteBuffer.allocate(4);
        payload.putInt(0);
        payload.flip();

        final RawFrame windowUpdate = new RawFrame(FrameType.WINDOW_UPDATE.getValue(), 0, 1, payload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(windowUpdate)))).doesNotThrowAnyException();

        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        final Exception cause = exceptionCaptor.getValue();
        Assertions.assertThat(cause).isInstanceOf(H2StreamResetException.class);
        Assertions.assertThat(H2Error.getByCode(((H2StreamResetException) cause).getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
    }

    @Test
    void testHeadersWithPriorityFlagAndShortPayloadRejected() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        final RawFrame headers = new RawFrame(
                FrameType.HEADERS.getValue(),
                FrameFlag.PRIORITY.getValue() | FrameFlag.END_HEADERS.getValue(),
                2,
                ByteBuffer.allocate(0));

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(headers))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.FRAME_SIZE_ERROR);
    }


    @Test
    void testFirstPeerFrameMustBeSettings() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        mux.onConnect();

        final RawFrame ping = new RawFrame(FrameType.PING.getValue(), 0, 0, ByteBuffer.wrap(new byte[8]));
        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(ping))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
    }

    @Test
    void testFirstPeerSettingsAckRejected() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        mux.onConnect();

        final RawFrame settingsAck = new RawFrame(FrameType.SETTINGS.getValue(), FrameFlag.ACK.getValue(), 0, null);
        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(settingsAck))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();
        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);
    }

    @Test
    void testInputRstStreamWithInvalidLengthOnUnseenStreamRejected() throws Exception {
        Mockito.when(protocolIOSession.write(ArgumentMatchers.any(ByteBuffer.class)))
                .thenAnswer(invocation -> {
                    final ByteBuffer buffer = invocation.getArgument(0, ByteBuffer.class);
                    final int remaining = buffer.remaining();
                    buffer.position(buffer.limit());
                    return remaining;
                });
        Mockito.doNothing().when(protocolIOSession).setEvent(ArgumentMatchers.anyInt());
        Mockito.doNothing().when(protocolIOSession).clearEvent(ArgumentMatchers.anyInt());

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);

        mux.onConnect();
        completeSettingsHandshake(mux);

        final RawFrame badRst = new RawFrame(FrameType.RST_STREAM.getValue(), 0, 1, null);

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(badRst))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.FRAME_SIZE_ERROR);
    }

    @Test
    void testHeadersWithPrioritySelfDependencyIsStreamProtocolError() throws Exception {
        final H2Config h2Config = H2Config.custom().build();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(128);
        final HPackEncoder encoder = new HPackEncoder(
                h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "example.test"));

        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final ByteBuffer payload = ByteBuffer.allocate(5 + headerBuf.length());
        payload.putInt(0x80000002); // exclusive bit set, dependency = stream 2 (self-dependency)
        payload.put((byte) 16);     // weight
        payload.put(headerBuf.array(), 0, headerBuf.length());
        payload.flip();

        final RawFrame headersFrame = new RawFrame(
                FrameType.HEADERS.getValue(),
                FrameFlag.PRIORITY.getValue() | FrameFlag.END_HEADERS.getValue(),
                2,
                payload);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(headersFrame)))).doesNotThrowAnyException();

        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        final Exception cause = exceptionCaptor.getValue();
        Assertions.assertThat(cause).isInstanceOf(H2StreamResetException.class);
        Assertions.assertThat(H2Error.getByCode(((H2StreamResetException) cause).getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);

        Mockito.verify(streamHandler, Mockito.never())
                .consumeHeader(ArgumentMatchers.anyList(), ArgumentMatchers.anyBoolean());
    }

    @Test
    void testDataOnRefusedStreamDuringGracefulShutdownDoesNotKillConnection() throws Exception {
        final H2Config h2Config = H2Config.custom().build();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.EVEN,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final HPackEncoder encoder = new HPackEncoder(
                h2Config.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/slow"),
                new BasicHeader(":authority", "example.test"));

        // Stream 1: an ordinary request left open (no END_STREAM), exactly the exchange a
        // graceful shutdown is meant to let finish.
        final ByteArrayBuffer headerBuf1 = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBuf1, headers, h2Config.isCompressionEnabled());
        final RawFrame stream1Headers = FRAME_FACTORY.createHeaders(
                1, ByteBuffer.wrap(headerBuf1.array(), 0, headerBuf1.length()), true, false);
        mux.onInput(ByteBuffer.wrap(encodeFrame(stream1Headers)));
        Mockito.verify(streamHandler).consumeHeader(ArgumentMatchers.anyList(), ArgumentMatchers.eq(false));

        // Simulate the connection already being in graceful shutdown: executeShutdown() has
        // already queued a GOAWAY and moved connState past ACTIVE, with streams still open.
        final Field connStateField = AbstractH2StreamMultiplexer.class.getDeclaredField("connState");
        connStateField.setAccessible(true);
        connStateField.set(mux, AbstractH2StreamMultiplexer.ConnectionHandshake.GRACEFUL_SHUTDOWN);

        // Stream 3: an ordinary new request whose bytes were already in flight before the peer
        // saw GOAWAY. HEADERS alone must be refused without harming the connection.
        final ByteArrayBuffer headerBuf3 = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBuf3, headers, h2Config.isCompressionEnabled());
        final RawFrame stream3Headers = FRAME_FACTORY.createHeaders(
                3, ByteBuffer.wrap(headerBuf3.array(), 0, headerBuf3.length()), true, false);
        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(stream3Headers))))
                .doesNotThrowAnyException();

        // The DATA that follows for that same, already-refused stream must not be treated as a
        // connection-level protocol error: it is an ordinary frame in flight when the refusal
        // was sent, not a fault on the peer's part. A non-empty payload exercises the stream
        // and connection flow-control accounting, not just the (no-op) null-payload path.
        final RawFrame stream3Data = FRAME_FACTORY.createData(
                3, ByteBuffer.wrap("ignored".getBytes(StandardCharsets.US_ASCII)), true);
        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(stream3Data))))
                .doesNotThrowAnyException();

        // Proof that the connection, and stream 1 in particular, survived: stream 1 must still
        // be live enough to process a new, unrelated DATA frame on it. Before the fix, stream
        // 3's DATA killed the whole connection and this would either throw or never be reached.
        final RawFrame stream1Data = FRAME_FACTORY.createData(
                1, ByteBuffer.wrap("body".getBytes(StandardCharsets.US_ASCII)), true);
        mux.onInput(ByteBuffer.wrap(encodeFrame(stream1Data)));
        Mockito.verify(streamHandler).consumeData(ArgumentMatchers.any(), ArgumentMatchers.eq(true));
        Mockito.verify(streamHandler, Mockito.never()).failed(ArgumentMatchers.any());
    }

    @Test
    void testHPackDecoderUsesConfiguredMaxHeaderListSizeImmediately() throws Exception {
        final int maxHeaderListSize = 128;

        final H2Config h2Config = H2Config.custom()
                .setMaxHeaderListSize(maxHeaderListSize)
                .build();

        final ProtocolIOSession ioSession = Mockito.mock(ProtocolIOSession.class);
        final HttpProcessor httpProcessor = Mockito.mock(HttpProcessor.class);
        final HandlerFactory<AsyncServerExchangeHandler> handlerFactory = Mockito.mock(HandlerFactory.class);

        final ServerH2StreamMultiplexer multiplexer = new ServerH2StreamMultiplexer(
                ioSession,
                httpProcessor,
                handlerFactory,
                CharCodingConfig.DEFAULT,
                h2Config);

        final HPackDecoder hPackDecoder = getHPackDecoder(multiplexer);

        Assertions.assertThat(getMaxListSize(hPackDecoder)).isEqualTo(maxHeaderListSize);
    }

    private int encoderTableSizeAfterRemoteSettings(final int headerTableSize) throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(headerTableSize);
            payload.flip();
            final RawFrame settingsFrame = new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload);
            mux.onInput(ByteBuffer.wrap(encodeFrame(settingsFrame)));
            return getHPackEncoder(mux).getMaxTableSize();
        } finally {
            mux.close();
        }
    }

    @Test
    void testRemoteHeaderTableSizeIsCappedForEncoder() throws Exception {
        Assertions.assertThat(encoderTableSizeAfterRemoteSettings(Integer.MAX_VALUE)).isEqualTo(H2Config.INIT.getHeaderTableSize());
    }

    @Test
    void testSmallerRemoteHeaderTableSizeIsHonouredByEncoder() throws Exception {
        Assertions.assertThat(encoderTableSizeAfterRemoteSettings(1024)).isEqualTo(1024);
        Assertions.assertThat(encoderTableSizeAfterRemoteSettings(0)).isEqualTo(0);
    }

    @Test
    void testRemoteHeaderTableSizeChangesRemainLocallyBounded() throws Exception {
        try (AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler)) {
            final HPackEncoder encoder = getHPackEncoder(mux);

            ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(1024);
            payload.flip();
            mux.onInput(ByteBuffer.wrap(
                    encodeFrame(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload))));
            Assertions.assertThat(encoder.getMaxTableSize()).isEqualTo(1024);

            payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(65536);
            payload.flip();
            mux.onInput(ByteBuffer.wrap(
                    encodeFrame(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload))));
            Assertions.assertThat(encoder.getMaxTableSize()).isEqualTo(H2Config.INIT.getHeaderTableSize());

            payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(0);
            payload.flip();
            mux.onInput(ByteBuffer.wrap(
                    encodeFrame(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload))));
            Assertions.assertThat(encoder.getMaxTableSize()).isEqualTo(0);

            payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(8192);
            payload.flip();
            mux.onInput(ByteBuffer.wrap(
                    encodeFrame(new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload))));
            Assertions.assertThat(encoder.getMaxTableSize()).isEqualTo(H2Config.INIT.getHeaderTableSize());
        }
    }


    @Test
    void testUnsignedHeaderTableSizeSettingAccepted() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.HEADER_TABLE_SIZE.getCode());
            payload.putInt(-1); // 0xffffffff
            payload.flip();

            final RawFrame settingsFrame =
                    new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload);

            Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(settingsFrame)))).doesNotThrowAnyException();
            Assertions.assertThat(getRemoteConfig(mux).getHeaderTableSize()).isEqualTo(-1);
            Assertions.assertThat(getHPackEncoder(mux).getMaxTableSize()).isEqualTo(H2Config.INIT.getHeaderTableSize());
        } finally {
            mux.close();
        }
    }

    @Test
    void testUnsignedMaxConcurrentStreamsSettingAccepted() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.MAX_CONCURRENT_STREAMS.getCode());
            payload.putInt(Integer.MIN_VALUE); // 0x80000000
            payload.flip();

            final RawFrame settingsFrame =
                    new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload);

            Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(settingsFrame)))).doesNotThrowAnyException();
            Assertions.assertThat(getRemoteConfig(mux).getMaxConcurrentStreams()).isEqualTo(Integer.MIN_VALUE);
        } finally {
            mux.close();
        }
    }

    @Test
    void testUnsignedMaxHeaderListSizeSettingAccepted() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler);
        try {
            final ByteBuffer payload = ByteBuffer.allocate(6);
            payload.putShort((short) H2Param.MAX_HEADER_LIST_SIZE.getCode());
            payload.putInt(-1); // 0xffffffff
            payload.flip();

            final RawFrame settingsFrame =
                    new RawFrame(FrameType.SETTINGS.getValue(), 0, 0, payload);

            Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(settingsFrame)))).doesNotThrowAnyException();
            Assertions.assertThat(getRemoteConfig(mux).getMaxHeaderListSize()).isEqualTo(-1);
        } finally {
            mux.close();
        }
    }

    private static H2Config getRemoteConfig(final AbstractH2StreamMultiplexer multiplexer) throws Exception {
        final Field field = AbstractH2StreamMultiplexer.class.getDeclaredField("remoteConfig");
        field.setAccessible(true);
        return (H2Config) field.get(multiplexer);
    }

    private static HPackEncoder getHPackEncoder(final AbstractH2StreamMultiplexer multiplexer) throws Exception {
        final Field field = AbstractH2StreamMultiplexer.class.getDeclaredField("hPackEncoder");
        field.setAccessible(true);
        return (HPackEncoder) field.get(multiplexer);
    }

    private static HPackDecoder getHPackDecoder(final AbstractH2StreamMultiplexer multiplexer) throws Exception {
        final Field field = AbstractH2StreamMultiplexer.class.getDeclaredField("hPackDecoder");
        field.setAccessible(true);
        return (HPackDecoder) field.get(multiplexer);
    }

    private static int getMaxListSize(final HPackDecoder hPackDecoder) throws Exception {
        final Field field = HPackDecoder.class.getDeclaredField("maxListSize");
        field.setAccessible(true);
        return field.getInt(hPackDecoder);
    }

    @Test
    void testDataOnReservedRemoteStreamIsConnectionProtocolError() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setPushEnabled(true)
                .build();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        // Existing client-initiated stream 1.
        final H2StreamChannel stream1 = mux.createChannel(1);
        mux.createStream(stream1, streamHandler);

        // Receive PUSH_PROMISE for stream 2 -> stream 2 becomes reserved (remote).
        final ByteArrayBuffer headerBuf = new ByteArrayBuffer(256);
        final HPackEncoder encoder = new HPackEncoder(
                H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));

        final List<Header> headers = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(":path", "/pushed"));

        encoder.encodeHeaders(headerBuf, headers, h2Config.isCompressionEnabled());

        final ByteBuffer pushPayload = ByteBuffer.allocate(4 + headerBuf.length());
        pushPayload.putInt(2);
        pushPayload.put(headerBuf.array(), 0, headerBuf.length());
        pushPayload.flip();

        final RawFrame pushPromise = new RawFrame(
                FrameType.PUSH_PROMISE.getValue(),
                FrameFlag.END_HEADERS.getValue(),
                1,
                pushPayload);

        mux.onInput(ByteBuffer.wrap(encodeFrame(pushPromise)));

        // DATA is illegal while stream 2 is still reserved (remote).
        final RawFrame data = FRAME_FACTORY.createData(
                2,
                ByteBuffer.wrap(new byte[] {1, 2, 3}),
                false);

        final H2ConnectionException ex = Assertions.assertThatThrownBy(() ->
                        mux.onInput(ByteBuffer.wrap(encodeFrame(data))))
                .isInstanceOf(H2ConnectionException.class).asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class)).actual();

        Assertions.assertThat(H2Error.getByCode(ex.getCode())).isEqualTo(H2Error.PROTOCOL_ERROR);

        Mockito.verify(streamHandler, Mockito.never()).consumeData(
                ArgumentMatchers.any(ByteBuffer.class),
                ArgumentMatchers.anyBoolean());
    }

    @Test
    void testRefusedPushPromiseDoesNotLeakRemoteCountWhenResponseHeadersArriveLate() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setPushEnabled(true)
                .build();

        Mockito.doThrow(new H2StreamResetException(H2Error.REFUSED_STREAM, "Stream refused"))
                .when(streamHandler).consumePromise(ArgumentMatchers.anyList());

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        final H2StreamChannel stream1 = mux.createChannel(1);
        mux.createStream(stream1, streamHandler);

        final HPackEncoder encoder = new HPackEncoder(
                H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> promiseHeaders = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(":path", "/pushed"));
        final ByteArrayBuffer promiseHeaderBuf = new ByteArrayBuffer(256);
        encoder.encodeHeaders(promiseHeaderBuf, promiseHeaders, h2Config.isCompressionEnabled());
        final ByteBuffer pushPayload = ByteBuffer.allocate(4 + promiseHeaderBuf.length());
        pushPayload.putInt(2);
        pushPayload.put(promiseHeaderBuf.array(), 0, promiseHeaderBuf.length());
        pushPayload.flip();
        final RawFrame pushPromise = new RawFrame(
                FrameType.PUSH_PROMISE.getValue(), FrameFlag.END_HEADERS.getValue(), 1, pushPayload);

        // The push consumer refuses the promise (consumePromise throws above): stream 2 is
        // locally reset while it is still reserved, exactly as it is when nothing is registered
        // for the promised path.
        mux.onInput(ByteBuffer.wrap(encodeFrame(pushPromise)));

        final Field streamsField = AbstractH2StreamMultiplexer.class.getDeclaredField("streams");
        streamsField.setAccessible(true);
        final H2Streams h2Streams = (H2Streams) streamsField.get(mux);
        Assertions.assertThat(h2Streams.getRemoteCount())
                .as("refusing the promise must not count stream 2 as opened")
                .isZero();

        // The pushed response HEADERS arrive anyway, racing ahead of the RST_STREAM the refusal
        // already queued -- an ordinary network race, not a protocol violation.
        final ByteArrayBuffer responseHeaderBuf = new ByteArrayBuffer(64);
        encoder.encodeHeaders(responseHeaderBuf, Collections.singletonList(new BasicHeader(":status", "200")),
                h2Config.isCompressionEnabled());
        final RawFrame responseHeaders = FRAME_FACTORY.createHeaders(
                2, ByteBuffer.wrap(responseHeaderBuf.array(), 0, responseHeaderBuf.length()), true, true);

        mux.onInput(ByteBuffer.wrap(encodeFrame(responseHeaders)));

        Assertions.assertThat(h2Streams.getRemoteCount())
                .as("a stream already refused while reserved must never be counted as opened, however late its response headers arrive")
                .isZero();
    }

    @Test
    void testPushPromiseOnExpiredStreamStillDecodesKeepingHPackInSync() throws Exception {
        final H2Config h2Config = H2Config.custom()
                .setPushEnabled(true)
                .build();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                h2Config,
                h2StreamListener,
                () -> streamHandler);

        // Existing client-initiated stream 1, already expired by the time its PUSH_PROMISE
        // arrives.
        final H2StreamChannel stream1 = mux.createChannel(1);
        mux.createStream(stream1, streamHandler);

        final Field streamsField = AbstractH2StreamMultiplexer.class.getDeclaredField("streams");
        streamsField.setAccessible(true);
        final H2Streams h2Streams = (H2Streams) streamsField.get(mux);
        final H2Stream stream = h2Streams.lookupValid(1);
        stream.setTimeout(Timeout.ofMilliseconds(50));
        final Field lastActivityField = H2Stream.class.getDeclaredField("lastActivityNanos");
        lastActivityField.setAccessible(true);
        lastActivityField.set(stream, System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(100));

        // One shared encoder plays the peer: WITH_INDEXING is the default representation, so a
        // header sent once is a candidate to be referenced by index alone the next time.
        final HPackEncoder encoder = new HPackEncoder(
                H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final List<Header> promiseHeaders = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(":path", "/pushed"),
                new BasicHeader("x-shared", "tracked-value"));
        final ByteArrayBuffer promiseHeaderBuf = new ByteArrayBuffer(256);
        encoder.encodeHeaders(promiseHeaderBuf, promiseHeaders, h2Config.isCompressionEnabled());
        final ByteBuffer pushPayload = ByteBuffer.allocate(4 + promiseHeaderBuf.length());
        pushPayload.putInt(2);
        pushPayload.put(promiseHeaderBuf.array(), 0, promiseHeaderBuf.length());
        pushPayload.flip();
        final RawFrame pushPromise = new RawFrame(
                FrameType.PUSH_PROMISE.getValue(), FrameFlag.END_HEADERS.getValue(), 1, pushPayload);

        // The parent stream is expired, but the promise's header block must still be decoded.
        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(pushPromise))))
                .doesNotThrowAnyException();
        Mockito.verify(streamHandler).failed(exceptionCaptor.capture());
        Assertions.assertThat(exceptionCaptor.getValue()).isInstanceOf(H2StreamTimeoutException.class);

        // A fresh request on a brand new, healthy stream repeats "x-shared", using the SAME
        // encoder: if the dynamic table stayed in sync, the peer encodes it as an index alone,
        // and decoding must still resolve it correctly.
        final List<Header> nextHeaders = Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "https"),
                new BasicHeader(":authority", "example.test"),
                new BasicHeader(":path", "/other"),
                new BasicHeader("x-shared", "tracked-value"));
        final ByteArrayBuffer nextHeaderBuf = new ByteArrayBuffer(256);
        encoder.encodeHeaders(nextHeaderBuf, nextHeaders, h2Config.isCompressionEnabled());
        final RawFrame nextHeadersFrame = FRAME_FACTORY.createHeaders(
                3, ByteBuffer.wrap(nextHeaderBuf.array(), 0, nextHeaderBuf.length()), true, false);

        // Stream 3: a second, otherwise ordinary client-initiated request already in flight.
        final H2StreamChannel stream3 = mux.createChannel(3);
        mux.createStream(stream3, streamHandler);

        Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(nextHeadersFrame))))
                .as("the connection's HPACK decoder must have decoded the dropped-stream promise to stay in sync with the peer's encoder table")
                .doesNotThrowAnyException();
        Mockito.verify(streamHandler).consumeHeader(headersCaptor.capture(), ArgumentMatchers.eq(false));
        Assertions.assertThat(headersCaptor.getValue())
                .usingElementComparator((a, b) -> a.getName().equals(b.getName()) && a.getValue().equals(b.getValue()) ? 0 : 1)
                .contains(new BasicHeader("x-shared", "tracked-value"));
    }

    @Test
    void testMalformedSettingsAfterOverheadLimitReportsFrameSizeError() throws Exception {
        // A limiter without tokens that cannot refill: the multiplexer takes its timestamps
        // from System#nanoTime(), which is always earlier than the one used here.
        final FrameLimitController limiter = new FrameLimitController(
                1, 1,
                FrameLimitController.RST_STREAM_CAPACITY, FrameLimitController.RST_STREAM_REFILL_PER_SECOND,
                FrameLimitController.RST_STREAM_MAX_AGE_NANOS);
        Assertions.assertThat(limiter.acceptControlFrame(Long.MAX_VALUE)).isTrue();

        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession,
                FRAME_FACTORY,
                StreamIdGenerator.ODD,
                httpProcessor,
                CharCodingConfig.DEFAULT,
                H2Config.custom().build(),
                h2StreamListener,
                () -> streamHandler,
                null,
                Timeout.ofSeconds(5),
                limiter);

        final RawFrame malformed = new RawFrame(
                FrameType.SETTINGS.getValue(), 0, 0, ByteBuffer.wrap(new byte[1]));
        Assertions.assertThatThrownBy(() -> feedFrame(mux, malformed))
                .isInstanceOf(H2ConnectionException.class)
                .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                .extracting(ex -> H2Error.getByCode(ex.getCode()))
                .isEqualTo(H2Error.FRAME_SIZE_ERROR);

        final RawFrame valid = new RawFrame(
                FrameType.SETTINGS.getValue(), 0, 0, ByteBuffer.allocate(0));
        Assertions.assertThatThrownBy(() -> feedFrame(mux, valid))
                .isInstanceOf(H2ConnectionException.class)
                .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                .extracting(ex -> H2Error.getByCode(ex.getCode()))
                .isEqualTo(H2Error.ENHANCE_YOUR_CALM);
    }
    @Test
    void testRapidResetRejectsExcessivePeerCancellations() throws Exception {
        final H2Config config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN, httpProcessor,
                CharCodingConfig.DEFAULT, config, h2StreamListener, () -> streamHandler,
                null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final ByteArrayBuffer headerBlock = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBlock, Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "localhost")), config.isCompressionEnabled());

        for (final int streamId : new int[] {1, 3}) {
            final RawFrame headers = FRAME_FACTORY.createHeaders(streamId,
                    ByteBuffer.wrap(headerBlock.array(), 0, headerBlock.length()), true, true);
            mux.onInput(ByteBuffer.wrap(encodeFrame(headers)));
            final RawFrame reset = FRAME_FACTORY.createResetStream(streamId, H2Error.CANCEL);
            if (streamId == 1) {
                Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(reset))))
                        .doesNotThrowAnyException();
            } else {
                Assertions.assertThatThrownBy(() ->
                                mux.onInput(ByteBuffer.wrap(encodeFrame(reset))))
                        .isInstanceOf(H2ConnectionException.class)
                        .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                        .extracting(ex -> H2Error.getByCode(ex.getCode()))
                        .isEqualTo(H2Error.ENHANCE_YOUR_CALM);
            }
        }
    }

    @Test
    void testResetOfLocallyInitiatedStreamsDoesNotExhaustRemoteLimit() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.ODD, httpProcessor,
                CharCodingConfig.DEFAULT, H2Config.custom().build(), h2StreamListener,
                () -> streamHandler, null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        for (final int streamId : new int[] {1, 3}) {
            mux.createStream(mux.createChannel(streamId), streamHandler);
            final RawFrame reset = FRAME_FACTORY.createResetStream(streamId, H2Error.CANCEL);
            Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(reset))))
                    .doesNotThrowAnyException();
        }
    }

    // A peer can get the server to locally reset a stream it just opened without ever sending
    // RST_STREAM, for example with a zero-increment WINDOW_UPDATE (RFC 9113, section 6.9: a
    // flow-control window increment of 0 is a PROTOCOL_ERROR). Left uncharged, this bypasses
    // the rapid-reset defense above entirely: every request still reaches the handler and the
    // stream is freed immediately, so SETTINGS_MAX_CONCURRENT_STREAMS never applies either.
    @Test
    void testServerTriggeredResetViaZeroWindowUpdateRejectsExcessiveResets() throws Exception {
        final H2Config config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN, httpProcessor,
                CharCodingConfig.DEFAULT, config, h2StreamListener, () -> streamHandler,
                null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final ByteArrayBuffer headerBlock = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBlock, Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "localhost")), config.isCompressionEnabled());

        for (final int streamId : new int[] {1, 3}) {
            final RawFrame headers = FRAME_FACTORY.createHeaders(streamId,
                    ByteBuffer.wrap(headerBlock.array(), 0, headerBlock.length()), true, true);
            mux.onInput(ByteBuffer.wrap(encodeFrame(headers)));
            // FrameFactory#createWindowUpdate rejects a zero increment as illegal to send;
            // build the raw frame directly, the way a non-conforming peer would.
            final RawFrame zeroWindowUpdate = new RawFrame(
                    FrameType.WINDOW_UPDATE.getValue(), 0, streamId, ByteBuffer.wrap(new byte[4]));
            if (streamId == 1) {
                Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(zeroWindowUpdate))))
                        .doesNotThrowAnyException();
            } else {
                Assertions.assertThatThrownBy(() ->
                                mux.onInput(ByteBuffer.wrap(encodeFrame(zeroWindowUpdate))))
                        .isInstanceOf(H2ConnectionException.class)
                        .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                        .extracting(ex -> H2Error.getByCode(ex.getCode()))
                        .isEqualTo(H2Error.ENHANCE_YOUR_CALM);
            }
        }
    }

    // DATA arriving after the peer's own END_STREAM is another frame-level fault that locally
    // resets the stream (STREAM_CLOSED) without any RST_STREAM ever being sent.
    @Test
    void testServerTriggeredResetViaDataPastEndStreamRejectsExcessiveResets() throws Exception {
        final H2Config config = H2Config.custom().build();
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN, httpProcessor,
                CharCodingConfig.DEFAULT, config, h2StreamListener, () -> streamHandler,
                null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final ByteArrayBuffer headerBlock = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBlock, Arrays.asList(
                new BasicHeader(":method", "GET"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "localhost")), config.isCompressionEnabled());

        for (final int streamId : new int[] {1, 3}) {
            final RawFrame headers = FRAME_FACTORY.createHeaders(streamId,
                    ByteBuffer.wrap(headerBlock.array(), 0, headerBlock.length()), true, true);
            mux.onInput(ByteBuffer.wrap(encodeFrame(headers)));
            final RawFrame dataPastEndStream = FRAME_FACTORY.createData(
                    streamId, ByteBuffer.wrap(new byte[] {1}), false);
            if (streamId == 1) {
                Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(dataPastEndStream))))
                        .doesNotThrowAnyException();
            } else {
                Assertions.assertThatThrownBy(() ->
                                mux.onInput(ByteBuffer.wrap(encodeFrame(dataPastEndStream))))
                        .isInstanceOf(H2ConnectionException.class)
                        .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                        .extracting(ex -> H2Error.getByCode(ex.getCode()))
                        .isEqualTo(H2Error.ENHANCE_YOUR_CALM);
            }
        }
    }

    // Undecodable request content resets the stream with INTERNAL_ERROR, a code that is not
    // itself in the general peer-fault list, but the peer-supplied bytes still drive the reset,
    // so it must still be charged (H2Stream#localReset(Exception, int, boolean)).
    @Test
    void testUndecodableRequestContentRejectsExcessiveResets() throws Exception {
        final H2Config config = H2Config.custom().build();
        Mockito.doThrow(new java.nio.charset.MalformedInputException(1))
                .when(streamHandler).consumeData(ArgumentMatchers.any(), ArgumentMatchers.anyBoolean());
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN, httpProcessor,
                CharCodingConfig.DEFAULT, config, h2StreamListener, () -> streamHandler,
                null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        final HPackEncoder encoder = new HPackEncoder(H2Config.INIT.getHeaderTableSize(),
                CharCodingSupport.createEncoder(CharCodingConfig.DEFAULT));
        final ByteArrayBuffer headerBlock = new ByteArrayBuffer(128);
        encoder.encodeHeaders(headerBlock, Arrays.asList(
                new BasicHeader(":method", "POST"),
                new BasicHeader(":scheme", "http"),
                new BasicHeader(":path", "/"),
                new BasicHeader(":authority", "localhost")), config.isCompressionEnabled());

        for (final int streamId : new int[] {1, 3}) {
            final RawFrame headers = FRAME_FACTORY.createHeaders(streamId,
                    ByteBuffer.wrap(headerBlock.array(), 0, headerBlock.length()), true, false);
            mux.onInput(ByteBuffer.wrap(encodeFrame(headers)));
            final RawFrame malformedData = FRAME_FACTORY.createData(
                    streamId, ByteBuffer.wrap(new byte[] {(byte) 0xFF}), true);
            if (streamId == 1) {
                Assertions.assertThatCode(() -> mux.onInput(ByteBuffer.wrap(encodeFrame(malformedData))))
                        .doesNotThrowAnyException();
            } else {
                Assertions.assertThatThrownBy(() ->
                                mux.onInput(ByteBuffer.wrap(encodeFrame(malformedData))))
                        .isInstanceOf(H2ConnectionException.class)
                        .asInstanceOf(InstanceOfAssertFactories.type(H2ConnectionException.class))
                        .extracting(ex -> H2Error.getByCode(ex.getCode()))
                        .isEqualTo(H2Error.ENHANCE_YOUR_CALM);
            }
        }
    }

    // An application cancelling its own exchange (CANCEL) on a peer-initiated stream is not a
    // peer-triggered frame fault and must not draw down the same budget that WINDOW_UPDATE/DATA
    // abuse now shares with RST_STREAM.
    @Test
    void testApplicationCancelDoesNotExhaustRapidResetLimit() throws Exception {
        final AbstractH2StreamMultiplexer mux = new H2StreamMultiplexerImpl(
                protocolIOSession, FRAME_FACTORY, StreamIdGenerator.EVEN, httpProcessor,
                CharCodingConfig.DEFAULT, H2Config.custom().build(), h2StreamListener,
                () -> streamHandler, null, Timeout.ofSeconds(5),
                new FrameLimitController(
                        FrameLimitController.CONTROL_FRAME_CAPACITY, FrameLimitController.CONTROL_FRAME_REFILL_PER_SECOND,
                        1, 1, TimeUnit.DAYS.toNanos(1)));

        for (final int streamId : new int[] {1, 3}) {
            final H2Stream stream = mux.createStream(mux.createChannel(streamId), streamHandler);
            Assertions.assertThatCode(stream::localResetCancelled).doesNotThrowAnyException();
        }
    }

}