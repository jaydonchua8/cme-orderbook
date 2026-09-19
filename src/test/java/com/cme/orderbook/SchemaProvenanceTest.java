package com.cme.orderbook;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the committed CME schema to the exact bytes retrieved from CME's public FTP.
 * Everything downstream (codecs, tests, benchmarks) assumes the schema is the real one;
 * this fails loudly if it is ever edited or replaced.
 */
class SchemaProvenanceTest {
    static final String EXPECTED_SHA256 = "f45ebadf65ccb1a2d416f00ee755480072ecff030970cc170a78540541d78d60";

    @Test
    void schemaMatchesRetrievedBytes() throws Exception {
        final byte[] bytes = Files.readAllBytes(Path.of("schema/templates_FixBinary.xml"));
        assertEquals(146_935, bytes.length, "schema size");
        final byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        assertEquals(EXPECTED_SHA256, HexFormat.of().formatHex(digest), "schema sha256");
    }

    @Test
    void generatedCodecsMatchSchemaIdentity() {
        assertEquals(1, mktdata.MessageHeaderDecoder.SCHEMA_ID);
        assertEquals(13, mktdata.MessageHeaderDecoder.SCHEMA_VERSION);
        assertEquals(46, mktdata.MDIncrementalRefreshBook46Decoder.TEMPLATE_ID);
        assertEquals(52, mktdata.SnapshotFullRefresh52Decoder.TEMPLATE_ID);
    }
}
