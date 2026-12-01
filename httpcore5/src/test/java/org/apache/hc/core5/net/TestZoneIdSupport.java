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
package org.apache.hc.core5.net;

import java.util.stream.Stream;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TestZoneIdSupport {

    static Stream<Arguments> ipv6Literals() {
        // @formatter:off
        return Stream.of(new String[][] {
            {"::", "[::]"},
            {"::1", "[::1]"},
            {"2001:db8::1", "[2001:db8::1]"},
            {"2001:db8::", "[2001:db8::]"},
            {"0:0:0:0:0:0:0:1", "[0:0:0:0:0:0:0:1]"},
            {"0000:0000:0000:0000:0000:0000:0000:0001", "[0000:0000:0000:0000:0000:0000:0000:0001]"},
            {"2001:DB8:ABCD:12:3456:789A:BCDE:F012", "[2001:DB8:ABCD:12:3456:789A:BCDE:F012]"},
            {"::ffff:192.0.2.1", "[::ffff:192.0.2.1]"},
            {"fe80::1%eth0", "[fe80::1%25eth0]"},
            {"fe80::1%1", "[fe80::1%251]"},
            {"fe80::1%25", "[fe80::1%2525]"},
            {"fe80::1%en1-._~x ", "[fe80::1%25en1-._~x%20]"},
            {"fe80::1%eth%2f0", "[fe80::1%25eth%2f0]"},
            {"fe80::1%éth0", "[fe80::1%25%C3%A9th0]"}
        }).flatMap(literal -> Stream.of(
                Arguments.of(literal[0], literal[1]),
                Arguments.of(literal[1], literal[1])));
        // @formatter:on
    }

    @ParameterizedTest
    @MethodSource("ipv6Literals")
    void testAppendBracketedIpv6(final String host, final String expected) {
        for (final CharSequence input : new CharSequence[] { host, new StringBuilder(host) }) {
            for (final String prefix : new String[] { "", "http://user@" }) {
                final StringBuilder buf = new StringBuilder(prefix);
                Assertions.assertThat(ZoneIdSupport.appendBracketedIPv6(buf, input)).isTrue();
                Assertions.assertThat(buf.toString()).isEqualTo(prefix + expected);
            }
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "example.com", "127.0.0.1", "host:80", ":", "[]", "[example.com]", "host%zone::id" })
    void testNonIpv6LeavesBufferUnchanged(final String host) {
        final StringBuilder buf = new StringBuilder("prefix");
        Assertions.assertThat(ZoneIdSupport.appendBracketedIPv6(buf, host)).isFalse();
        Assertions.assertThat(buf.toString()).isEqualTo("prefix");
    }

    @ParameterizedTest
    @ValueSource(strings = { "[fe80::1%eth0]", "[fe80::1%1]" })
    void testPreservesBracketedLiteralWithUnencodedZoneId(final String host) {
        final StringBuilder buf = new StringBuilder();
        Assertions.assertThat(ZoneIdSupport.appendBracketedIPv6(buf, host)).isTrue();
        Assertions.assertThat(buf.toString()).isEqualTo(host);
    }
}
