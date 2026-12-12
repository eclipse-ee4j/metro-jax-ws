/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Distribution License v. 1.0, which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */

package com.sun.xml.ws.api.streaming;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import com.sun.xml.ws.streaming.XMLReaderException;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

public class XMLStreamReaderFactoryEncodingTest {

    private static String textOf(byte[] xml, String encoding) throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create(null, new ByteArrayInputStream(xml), encoding, true);
        try {
            StringBuilder sb = new StringBuilder();
            while (r.hasNext()) {
                int e = r.next();
                if (e == XMLStreamConstants.START_ELEMENT) {
                    sb.append('<').append(r.getLocalName()).append('>');
                } else if (e == XMLStreamConstants.CHARACTERS) {
                    sb.append(r.getText());
                }
            }
            return sb.toString();
        } finally {
            r.close();
        }
    }

    private static byte[] doc(String body, Charset cs) {
        return ("<a><b>" + body + "</b></a>").getBytes(cs);
    }

    /** Guards against passing a null/wrong encoding to the parser. Passes on the old code too. */
    @Test
    public void contentTypeCharsetWinsOverXmlDeclaration() throws Exception {
        byte[] xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a>é</a>".getBytes(StandardCharsets.UTF_8);
        Assert.assertEquals("<a>é", textOf(xml, "UTF-8"));
    }

    /** Guards against dropping the systemId != null fallback. Passes on the old code too. */
    @Test
    public void systemIdIsStillUsed() throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create("urn:test:sys", new ByteArrayInputStream(doc("x", StandardCharsets.UTF_8)), "UTF-8", true);
        try {
            r.next();
            Assert.assertEquals("urn:test:sys", r.getLocation().getSystemId());
        } finally {
            r.close();
        }
    }

    /** Guards against widening the new path to all charsets (Woodstox decodes UTF-32 without byte order as little endian). Passes on the old code too. */
    @Test
    public void utf32WithoutEndiannessIsBigEndian() throws Exception {
        Assert.assertEquals("<a><b>x", textOf(doc("x", Charset.forName("UTF-32")), "UTF-32"));
    }

    /** Guards against widening the new path to all charsets (Woodstox rejects US-ASCII bytes above 0x7F). Passes on the old code too. */
    @Test
    public void asciiBytesAboveSevenBitAreReplaced() throws Exception {
        byte[] x = {'<', 'a', '>', (byte) 0xE9, '<', '/', 'a', '>'};
        Assert.assertEquals("<a>\ufffd", textOf(x, "US-ASCII"));
    }

    /** The headline behaviour change: a byte that is not valid UTF-8 used to become U+FFFD, now it is an error. */
    @Test
    public void malformedUtf8IsRejectedByTheStaxDecoder() throws Exception {
        byte[] x = {'<', 'a', '>', (byte) 0xC3, (byte) 0x28, '<', '/', 'a', '>'};
        try {
            textOf(x, "UTF-8");
            Assert.fail("0xC3 0x28 is not valid UTF-8");
        } catch (RuntimeException expected) {
            // expected
        }
    }

    /**
     * Documents a deliberate difference: U+FFFE and U+FFFF are not XML 1.0 characters. Woodstox rejects
     * them when it decodes UTF-8 itself, while the previous InputStreamReader path let them through.
     */
    @Test
    public void utf8NonCharactersAreRejectedByTheStaxDecoder() throws Exception {
        byte[] x = {'<', 'a', '>', (byte) 0xEF, (byte) 0xBF, (byte) 0xBF, '<', '/', 'a', '>'};
        try {
            textOf(x, "UTF-8");
            Assert.fail("U+FFFF is not an XML character");
        } catch (XMLReaderException expected) {
            // expected
        }
    }

    @Test
    public void creatingAReaderForAKnownEncodingDoesNotAllocateADecoderBuffer() throws Exception {
        Assume.assumeTrue(XMLStreamReaderFactory.get() instanceof XMLStreamReaderFactory.Woodstox);
        // com.sun.management is not readable from this module, so go through reflection
        Object mx = ManagementFactory.getThreadMXBean();
        java.lang.reflect.Method allocated;
        try {
            Class<?> api = Class.forName("com.sun.management.ThreadMXBean");
            Assume.assumeTrue(api.isInstance(mx));
            Assume.assumeTrue((Boolean) api.getMethod("isThreadAllocatedMemorySupported").invoke(mx));
            api.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(mx, true);
            allocated = api.getMethod("getThreadAllocatedBytes", long.class);
        } catch (ReflectiveOperationException e) {
            Assume.assumeNoException(e);
            return;
        }
        // a system id forces the InputStreamReader path: that is the baseline
        long baseline = allocatedPerReader(mx, allocated, "urn:test:sys", "UTF-8");
        for (String enc : new String[] {"UTF-8", "utf8", "ISO-8859-1", "ISO8859_1"}) {
            long perReader = allocatedPerReader(mx, allocated, null, enc);
            // An InputStreamReader allocates an 8 KiB decoder buffer per reader; the new path must save most of it.
            Assert.assertTrue(enc + ": " + perReader + " bytes per reader, baseline " + baseline, perReader + 4096 < baseline);
        }
    }

    private static long allocatedPerReader(Object mx, java.lang.reflect.Method allocated, String systemId, String enc) throws Exception {
        byte[] xml = doc("hello", StandardCharsets.UTF_8);
        for (int i = 0; i < 2000; i++) {   // warm up, also fills the parser's buffer recycler
            read(systemId, xml, enc);
        }
        long id = Thread.currentThread().getId();
        int n = 500;
        long before = (Long) allocated.invoke(mx, id);
        for (int i = 0; i < n; i++) {
            read(systemId, xml, enc);
        }
        return ((Long) allocated.invoke(mx, id) - before) / n;
    }

    private static void read(String systemId, byte[] xml, String enc) throws Exception {
        XMLStreamReader r = XMLStreamReaderFactory.create(systemId, new ByteArrayInputStream(xml), enc, true);
        try {
            while (r.hasNext()) {
                r.next();
            }
        } finally {
            r.close();
        }
    }
}
