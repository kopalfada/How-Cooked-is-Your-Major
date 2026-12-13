/*
 * MODIFIED FILE: copy of org.apache.pdfbox.filter.FilterFactory from Apache PDFBox 3.0.8.
 * Change: the image codecs (DCT, CCITTFax, JPX, JBIG2) need javax.imageio / AWT, which do not
 * exist on Android. They are now created defensively, and a codec whose classes cannot be
 * linked is replaced by a filter that fails with an IOException when used. Without this,
 * the factory's constructor would throw NoClassDefFoundError and no stream could be
 * written at all. engine/build.gradle.kts excludes the original class from the PDFBox jar.
 */
/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.pdfbox.filter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;

/**
 * Factory for Filter classes.
 *
 * @author Ben Litchfield
 */
public final class FilterFactory
{
    /**
     * Singleton instance.
     */
    public static final FilterFactory INSTANCE = new FilterFactory();

    private final Map<COSName, Filter> filters = new HashMap<>();

    private FilterFactory()
    {
        Filter flate = new FlateFilter();
        Filter lzw = new LZWFilter();
        Filter asciiHex = new ASCIIHexFilter();
        Filter ascii85 = new ASCII85Filter();
        Filter runLength = new RunLengthDecodeFilter();
        Filter crypt = new CryptFilter();

        Filter dct;
        try
        {
            dct = new DCTFilter();
        }
        catch (LinkageError e)
        {
            dct = new UnavailableFilter(COSName.DCT_DECODE, e);
        }
        Filter ccittFax;
        try
        {
            ccittFax = new CCITTFaxFilter();
        }
        catch (LinkageError e)
        {
            ccittFax = new UnavailableFilter(COSName.CCITTFAX_DECODE, e);
        }
        Filter jpx;
        try
        {
            jpx = new JPXFilter();
        }
        catch (LinkageError e)
        {
            jpx = new UnavailableFilter(COSName.JPX_DECODE, e);
        }
        Filter jbig2;
        try
        {
            jbig2 = new JBIG2Filter();
        }
        catch (LinkageError e)
        {
            jbig2 = new UnavailableFilter(COSName.JBIG2_DECODE, e);
        }

        filters.put(COSName.FLATE_DECODE, flate);
        filters.put(COSName.FLATE_DECODE_ABBREVIATION, flate);
        filters.put(COSName.DCT_DECODE, dct);
        filters.put(COSName.DCT_DECODE_ABBREVIATION, dct);
        filters.put(COSName.CCITTFAX_DECODE, ccittFax);
        filters.put(COSName.CCITTFAX_DECODE_ABBREVIATION, ccittFax);
        filters.put(COSName.LZW_DECODE, lzw);
        filters.put(COSName.LZW_DECODE_ABBREVIATION, lzw);
        filters.put(COSName.ASCII_HEX_DECODE, asciiHex);
        filters.put(COSName.ASCII_HEX_DECODE_ABBREVIATION, asciiHex);
        filters.put(COSName.ASCII85_DECODE, ascii85);
        filters.put(COSName.ASCII85_DECODE_ABBREVIATION, ascii85);
        filters.put(COSName.RUN_LENGTH_DECODE, runLength);
        filters.put(COSName.RUN_LENGTH_DECODE_ABBREVIATION, runLength);
        filters.put(COSName.CRYPT, crypt);
        filters.put(COSName.JPX_DECODE, jpx);
        filters.put(COSName.JBIG2_DECODE, jbig2);
    }

    /** Stand-in for an image codec that cannot run on this platform. */
    private static final class UnavailableFilter extends Filter
    {
        private final COSName name;
        private final LinkageError cause;

        UnavailableFilter(COSName name, LinkageError cause)
        {
            this.name = name;
            this.cause = cause;
        }

        @Override
        public DecodeResult decode(InputStream encoded, OutputStream decoded,
                COSDictionary parameters, int index) throws IOException
        {
            throw new IOException(name.getName() + " is not supported on this platform", cause);
        }

        @Override
        protected void encode(InputStream input, OutputStream encoded, COSDictionary parameters)
                throws IOException
        {
            throw new IOException(name.getName() + " is not supported on this platform", cause);
        }
    }

    /**
     * Returns a filter instance given its name as a string.
     * @param filterName the name of the filter to retrieve
     * @return the filter that matches the name
     * @throws IOException if the filter name was invalid
     */
    public Filter getFilter(String filterName) throws IOException
    {
        return getFilter(COSName.getPDFName(filterName));
    }

    /**
     * Returns a filter instance given its COSName.
     * @param filterName the name of the filter to retrieve
     * @return the filter that matches the name
     * @throws IOException if the filter name was invalid
     */
    public Filter getFilter(COSName filterName) throws IOException
    {
        Filter filter = filters.get(filterName);
        if (filter == null)
        {
            throw new IOException("Invalid filter: " + filterName);
        }
        return filter;
    }

    // returns all available filters, for testing
    Collection<Filter> getAllFilters()
    {
        return filters.values();
    }
}
