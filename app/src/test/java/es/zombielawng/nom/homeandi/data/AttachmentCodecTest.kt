package es.zombielawng.nom.homeandi.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Attachment persistence codec tests (Phase 3): round-trip of the new record
 * format plus backward compatibility with the legacy plain-string-array JSON
 * written before Phase 3.
 */
class AttachmentCodecTest {

    @Test
    fun `encodes and decodes records round-trip`() {
        val records = listOf(
            AttachmentRecord(
                path = "/storage/emulated/0/DCIM/photo.jpg",
                type = AttachmentRecord.TYPE_IMAGE,
                fileName = "photo.jpg",
                sizeBytes = 123_456
            ),
            AttachmentRecord(
                path = "",
                type = AttachmentRecord.TYPE_DOCUMENT,
                fileName = "notes.txt",
                sizeBytes = 42,
                extractedText = "hello world"
            )
        )

        val json = AttachmentCodec.encode(records)
        assertEquals(records, AttachmentCodec.decode(json))
    }

    @Test
    fun `decodes legacy plain string arrays as image records`() {
        val legacy = """["/sdcard/DCIM/Camera/IMG_001.jpg", "/sdcard/Pictures/shot.png"]"""

        val decoded = AttachmentCodec.decode(legacy)

        assertEquals(2, decoded.size)
        assertEquals("/sdcard/DCIM/Camera/IMG_001.jpg", decoded[0].path)
        assertEquals(AttachmentRecord.TYPE_IMAGE, decoded[0].type)
        assertEquals("IMG_001.jpg", decoded[0].fileName)
        assertEquals("shot.png", decoded[1].fileName)
        assertTrue(decoded[0].isImage)
    }

    @Test
    fun `returns empty list for null blank and malformed input`() {
        assertTrue(AttachmentCodec.decode(null).isEmpty())
        assertTrue(AttachmentCodec.decode("").isEmpty())
        assertTrue(AttachmentCodec.decode("   ").isEmpty())
        assertTrue(AttachmentCodec.decode("not json at all").isEmpty())
        // A JSON object is not a valid attachment list.
        assertTrue(AttachmentCodec.decode("""{"path": "x"}""").isEmpty())
    }

    @Test
    fun `skips blank legacy entries and keeps valid ones`() {
        val decoded = AttachmentCodec.decode("""["", "/sdcard/ok.jpg"]""")

        assertEquals(1, decoded.size)
        assertEquals("/sdcard/ok.jpg", decoded[0].path)
    }

    @Test
    fun `record with neither path nor extracted text is skipped`() {
        val decoded = AttachmentCodec.decode(
            """[{"path":"","type":"document","fileName":"ghost.txt"}]"""
        )

        assertTrue(decoded.isEmpty())
    }
}