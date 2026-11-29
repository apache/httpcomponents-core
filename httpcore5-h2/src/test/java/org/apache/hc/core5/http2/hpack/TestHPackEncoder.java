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
package org.apache.hc.core5.http2.hpack;

import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.util.ByteArrayBuffer;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class TestHPackEncoder {

    @Test
    void testMultipleTableSizeUpdatesSignalMinimumFirstThenFinal() throws Exception {
        final OutboundDynamicTable dynamicTable = new OutboundDynamicTable(4096);
        final HPackEncoder encoder = new HPackEncoder(dynamicTable, StandardCharsets.US_ASCII);
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.setMaxTableSize(1024);
        encoder.setMaxTableSize(2048);

        // No local resize until the next header block is encoded.
        Assertions.assertThat(dynamicTable.getMaxSize()).isEqualTo(4096);
        Assertions.assertThat(encoder.getMaxTableSize()).isEqualTo(2048);

        encoder.encodeHeader(dst, "x-test", "abc", false, false, false);

        // First 6 bytes must be:
        //   1024 => 0x3f 0xe1 0x07
        //   2048 => 0x3f 0xe1 0x0f
        final byte[] actual = Arrays.copyOf(dst.array(), dst.length());
        Assertions.assertThat(Arrays.copyOf(actual, 6)).containsExactly(new byte[]{
                0x3f, (byte) 0xe1, 0x07,
                0x3f, (byte) 0xe1, 0x0f
        });

        // Local encoder state must also end at the final advertised size.
        Assertions.assertThat(dynamicTable.getMaxSize()).isEqualTo(2048);
    }

    @Test
    void testShrinkThenRestoreOriginalStillEmitsTwoUpdates() throws Exception {
        final OutboundDynamicTable dynamicTable = new OutboundDynamicTable(4096);
        final HPackEncoder encoder = new HPackEncoder(dynamicTable, StandardCharsets.US_ASCII);
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.setMaxTableSize(1024);
        encoder.setMaxTableSize(4096);

        encoder.encodeHeader(dst, "x-test", "abc", false, false, false);

        final byte[] actual = Arrays.copyOf(dst.array(), dst.length());
        Assertions.assertThat(Arrays.copyOf(actual, 6)).containsExactly(new byte[]{
                0x3f, (byte) 0xe1, 0x07,
                0x3f, (byte) 0xe1, 0x1f
        });

        Assertions.assertThat(dynamicTable.getMaxSize()).isEqualTo(4096);
    }

    @Test
    void testTableSizeUpdateZeroThenRestore() throws Exception {
        final OutboundDynamicTable dynamicTable = new OutboundDynamicTable(4096);
        final HPackEncoder encoder = new HPackEncoder(dynamicTable, StandardCharsets.US_ASCII);
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.setMaxTableSize(0);
        encoder.setMaxTableSize(4096);

        encoder.encodeHeader(dst, "x-test", "abc", false, false, false);

        final byte[] actual = Arrays.copyOf(dst.array(), dst.length());
        Assertions.assertThat(Arrays.copyOf(actual, 4)).containsExactly(new byte[]{
                0x20,
                0x3f, (byte) 0xe1, 0x1f
        });

        Assertions.assertThat(dynamicTable.getMaxSize()).isEqualTo(4096);
    }

    @Test
    void testTableSizeUpdateIsNotRepeatedAcrossHeaderBlocks() throws Exception {
        final OutboundDynamicTable dynamicTable = new OutboundDynamicTable(4096);
        final HPackEncoder encoder = new HPackEncoder(dynamicTable, StandardCharsets.US_ASCII);

        encoder.setMaxTableSize(1024);

        final ByteArrayBuffer dst1 = new ByteArrayBuffer(128);
        encoder.encodeHeader(dst1, "x-a", "1", false, false, false);

        final ByteArrayBuffer dst2 = new ByteArrayBuffer(128);
        encoder.encodeHeader(dst2, "x-b", "2", false, false, false);

        final byte[] first = Arrays.copyOf(dst1.array(), dst1.length());
        Assertions.assertThat(Arrays.copyOf(first, 3)).containsExactly(new byte[]{
                0x3f, (byte) 0xe1, 0x07
        });

        final byte[] second = Arrays.copyOf(dst2.array(), dst2.length());
        Assertions.assertThat(second[0] & 0xe0).isNotEqualTo(0x20);
    }

    @Test
    void testHeaderValueAboveLatin1RangeIsSubstitutedNotLeakedOntoWireHuffman() throws Exception {
        // No charsetEncoder is the default. U+010A used to be narrowed to a bare LF; it must be
        // replaced with '?', as HTTP/1.1 output does (TextUtils#castAsByte).
        final HPackEncoder encoder = new HPackEncoder(4096, (CharsetEncoder) null);
        final List<Header> headers = Collections.singletonList(
                new BasicHeader("x-inject", "before" + (char) 0x010A + "after"));
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.encodeHeaders(dst, headers, false, true);

        final HPackDecoder decoder = new HPackDecoder(4096, (CharsetDecoder) null);
        final List<Header> decoded = decoder.decodeHeaders(ByteBuffer.wrap(Arrays.copyOf(dst.array(), dst.length())));
        Assertions.assertThat(decoded).extracting(Header::getValue).containsExactly("before?after");
    }

    @Test
    void testHeaderValueAboveLatin1RangeIsSubstitutedNotLeakedOntoWireLiteral() throws Exception {
        final HPackEncoder encoder = new HPackEncoder(4096, (CharsetEncoder) null);
        final List<Header> headers = Collections.singletonList(
                new BasicHeader("x-inject", "before" + (char) 0x010A + "after"));
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.encodeHeaders(dst, headers, false, false);

        final HPackDecoder decoder = new HPackDecoder(4096, (CharsetDecoder) null);
        final List<Header> decoded = decoder.decodeHeaders(ByteBuffer.wrap(Arrays.copyOf(dst.array(), dst.length())));
        Assertions.assertThat(decoded).extracting(Header::getValue).containsExactly("before?after");
    }

    @Test
    void testHeaderNameAboveLatin1RangeIsSubstitutedNotLeakedOntoWire() throws Exception {
        final HPackEncoder encoder = new HPackEncoder(4096, (CharsetEncoder) null);
        final List<Header> headers = Collections.singletonList(
                new BasicHeader("x-inject" + (char) 0x010A, "value"));
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.encodeHeaders(dst, headers, false, true);

        final HPackDecoder decoder = new HPackDecoder(4096, (CharsetDecoder) null);
        final List<Header> decoded = decoder.decodeHeaders(ByteBuffer.wrap(Arrays.copyOf(dst.array(), dst.length())));
        Assertions.assertThat(decoded).extracting(Header::getName).containsExactly("x-inject?");
    }

    @Test
    void testPrintableLatin1ValuesAreStillAcceptedWithoutConfiguredCharset() throws Exception {
        final HPackEncoder encoder = new HPackEncoder(4096, (CharsetEncoder) null);
        final List<Header> headers = Collections.singletonList(
                new BasicHeader("x-test", "caf" + (char) 0xE9)); // U+00E9, printable
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.encodeHeaders(dst, headers, false, true);

        final HPackDecoder decoder = new HPackDecoder(4096, (CharsetDecoder) null);
        final List<Header> decoded = decoder.decodeHeaders(ByteBuffer.wrap(Arrays.copyOf(dst.array(), dst.length())));
        Assertions.assertThat(decoded).extracting(Header::getValue).containsExactly("caf" + (char) 0xE9);
    }

    @Test
    void testC1ControlCharactersAreAlsoSubstitutedWithoutConfiguredCharset() throws Exception {
        // Deliberate, not just a side effect: filtering is by printability (TextUtils#isPrintable),
        // not merely "> 0xFF", so the C1 range (0x80-0x9F) is replaced too, same as HTTP/1.1.
        final HPackEncoder encoder = new HPackEncoder(4096, (CharsetEncoder) null);
        final List<Header> headers = Collections.singletonList(
                new BasicHeader("x-test", "a" + (char) 0x0080 + "b"));
        final ByteArrayBuffer dst = new ByteArrayBuffer(128);

        encoder.encodeHeaders(dst, headers, false, true);

        final HPackDecoder decoder = new HPackDecoder(4096, (CharsetDecoder) null);
        final List<Header> decoded = decoder.decodeHeaders(ByteBuffer.wrap(Arrays.copyOf(dst.array(), dst.length())));
        Assertions.assertThat(decoded).extracting(Header::getValue).containsExactly("a?b");
    }

}