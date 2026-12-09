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
package org.apache.hc.core5.http.message;

import java.util.concurrent.TimeUnit;

import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.util.CharArrayBuffer;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class HeaderParserBenchmark {

    final static LineParser LAZY = LazyLineParser.INSTANCE;
    final static LineParser BASIC = BasicLineParser.INSTANCE;

    public enum ParserImpl { LAZY, BASIC }

    @Param({ "LAZY", "BASIC" })
    public ParserImpl parserImpl;

    @Param({"Content-Type: text/plain; charset = UTF-8; param = value"})
    public String headerLine;

    private CharArrayBuffer buffer;
    private LineParser lineParser;

    @Setup
    public void setup() {
        buffer = new CharArrayBuffer(headerLine.length());
        buffer.append(headerLine);
        switch (parserImpl) {
            case LAZY:
                lineParser = LAZY;
                break;
            case BASIC:
                lineParser = BASIC;
                break;
            default:
                throw new IllegalStateException("Unexpected ParserImpl");
        }
    }

    @Benchmark
    public Header parseAsHeader() throws ParseException {
        return lineParser.parseHeader(buffer);
    }

    @Benchmark
    public ContentType parseAsVO() throws ParseException {
        final Header header = lineParser.parseHeader(buffer);
        return MessageSupport.parseHeaderValue(header, ContentType::parse);
    }

}
