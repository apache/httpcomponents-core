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

import java.util.ArrayList;
import java.util.List;

import org.apache.hc.core5.annotation.Internal;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.util.TextUtils;

/**
 * @since 5.5
 */
@Internal
public final class DefaultH2TrailersConverter {

    public final static DefaultH2TrailersConverter INSTANCE = new DefaultH2TrailersConverter();

    /**
     * Converts trailer names to lower case. HTTP/2 does not allow upper case characters in field names.
     */
    public List<? extends Header> convertOutbound(final List<? extends Header> trailers) throws ProtocolException {
        if (trailers == null || trailers.isEmpty()) {
            return null;
        }
        final List<Header> result = new ArrayList<>(trailers.size());
        for (int i = 0; i < trailers.size(); i++) {
            final Header trailer = trailers.get(i);
            final String name = TextUtils.toLowerCase(trailer.getName());
            if (!FieldValidationSupport.isNameLowerCaseValid(name)) {
                throw new ProtocolException("Trailer name '%s' is invalid", name);
            }
            result.add(new BasicHeader(name, trailer.getValue(), trailer.isSensitive()));
        }
        return result;
    }

    /**
     * Verifies trailers received from the opposite endpoint. Pseudo-headers are not allowed,
     * names must be in lower case, neither names nor values may contain characters that are
     * illegal in HTTP/2 fields, and values must not start or end with a whitespace character.
     */
    public List<? extends Header> convertInbound(final List<? extends Header> trailers) throws ProtocolException {
        if (trailers == null || trailers.isEmpty()) {
            return null;
        }
        for (int i = 0; i < trailers.size(); i++) {
            final Header trailer = trailers.get(i);
            final String name = trailer.getName();
            if (!FieldValidationSupport.isNameLowerCaseValid(name)) {
                throw new ProtocolException("Trailer name '%s' is invalid", name);
            }
            if (!FieldValidationSupport.isValueValid(trailer.getValue())) {
                throw new ProtocolException("Trailer value is invalid");
            }
        }
        return trailers;
    }

}
