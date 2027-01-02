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
package org.apache.hc.core5.http.impl.bootstrap;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ServerSocketFactory;

import org.apache.hc.core5.http.ExceptionListener;
import org.apache.hc.core5.http.HttpConnection;
import org.apache.hc.core5.io.CloseMode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class TestHttpServer {

    /**
     * Fails to accept a connection the given number of times.
     */
    static class FailingServerSocketFactory extends ServerSocketFactory {

        private final AtomicInteger failures;

        FailingServerSocketFactory(final int failures) {
            this.failures = new AtomicInteger(failures);
        }

        @Override
        public ServerSocket createServerSocket(final int port) throws IOException {
            return createServerSocket(port, 50, null);
        }

        @Override
        public ServerSocket createServerSocket(final int port, final int backlog) throws IOException {
            return createServerSocket(port, backlog, null);
        }

        @Override
        public ServerSocket createServerSocket(
                final int port, final int backlog, final InetAddress ifAddress) throws IOException {
            return new ServerSocket(port, backlog, ifAddress) {

                @Override
                public Socket accept() throws IOException {
                    if (failures.getAndDecrement() > 0) {
                        throw new SocketException("Too many open files");
                    }
                    return super.accept();
                }

            };
        }

    }

    /**
     * Keeps the exceptions that do not belong to a connection.
     */
    static class RecordingExceptionListener implements ExceptionListener {

        final BlockingQueue<Exception> exceptions = new LinkedBlockingQueue<>();

        @Override
        public void onError(final Exception ex) {
            exceptions.add(ex);
        }

        @Override
        public void onError(final HttpConnection connection, final Exception ex) {
        }

    }

    private static HttpServer createServer(final int failures, final ExceptionListener exceptionListener) {
        return ServerBootstrap.bootstrap()
                .setLocalAddress(InetAddress.getLoopbackAddress())
                .setServerSocketFactory(new FailingServerSocketFactory(failures))
                .register("*", (request, response, context) -> { })
                .setExceptionListener(exceptionListener)
                .create();
    }

    @Test
    void continuesAfterFailureToAccept() throws Exception {
        final RecordingExceptionListener listener = new RecordingExceptionListener();
        final HttpServer server = createServer(2, listener);
        server.start();
        try (final Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(server.getInetAddress(), server.getLocalPort()), 5000);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("GET / HTTP/1.0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            Assertions.assertEquals('H', socket.getInputStream().read());
            Assertions.assertEquals(2, listener.exceptions.size());
        } finally {
            server.close(CloseMode.IMMEDIATE);
        }
    }

    @Test
    void givesUpAfterTooManyFailuresToAccept() throws Exception {
        final RecordingExceptionListener listener = new RecordingExceptionListener();
        final HttpServer server = createServer(Integer.MAX_VALUE, listener);
        server.start();
        try {
            for (int i = 0; i < 51; i++) {
                Assertions.assertNotNull(listener.exceptions.poll(5, TimeUnit.SECONDS));
            }
            Assertions.assertNull(listener.exceptions.poll(500, TimeUnit.MILLISECONDS));
        } finally {
            server.close(CloseMode.IMMEDIATE);
        }
    }

}
