package com.archangel.assistant.voice

import com.archangel.assistant.voice.SpeechText.Segment
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTextTest {

    @Test fun `known Latin names become their Thai spelling`() {
        assertEquals("เปิด สปอติฟาย ให้แล้วค่ะ", SpeechText.prepare("เปิด Spotify ให้แล้วค่ะ"))
        assertEquals("เปิด ไลน์ ให้แล้วค่ะ", SpeechText.prepare("เปิด LINE ให้แล้วค่ะ"))
        assertEquals("เปิด ยูทูบ ให้แล้วค่ะ", SpeechText.prepare("เปิด youtube ให้แล้วค่ะ"))
    }

    @Test fun `longer names win over their prefixes`() {
        assertEquals("เปิด กูเกิลแมปส์ ให้แล้วค่ะ", SpeechText.prepare("เปิด Google Maps ให้แล้วค่ะ"))
        assertEquals("เปิด กูเกิล ให้แล้วค่ะ", SpeechText.prepare("เปิด Google ให้แล้วค่ะ"))
    }

    @Test fun `a name abutting Thai text is still a whole word`() {
        // No `\b` between Thai and Latin letters; the lookarounds handle it.
        assertEquals("แอพสปอติฟายค่ะ", SpeechText.prepare("แอพSpotifyค่ะ"))
    }

    @Test fun `a name inside a longer Latin word is left alone`() {
        assertEquals("Spotifyx", SpeechText.prepare("Spotifyx"))
    }

    @Test fun `all-Thai text is one Thai segment`() {
        assertEquals(
            listOf(Segment("เปิดเพลง แสงสุดท้าย ให้แล้วค่ะ", latin = false)),
            SpeechText.segments("เปิดเพลง แสงสุดท้าย ให้แล้วค่ะ"),
        )
    }

    @Test fun `a Latin title is its own segment, read as one phrase`() {
        assertEquals(
            listOf(
                Segment("เปิดเพลง", latin = false),
                Segment("Bocchi the Rock", latin = true),
                Segment("ให้แล้วค่ะ", latin = false),
            ),
            SpeechText.segments("เปิดเพลง Bocchi the Rock ให้แล้วค่ะ"),
        )
    }

    @Test fun `punctuation inside a title does not split it`() {
        assertEquals(
            listOf(Segment("Don't Stop Me Now", latin = true), Segment("ค่ะ", latin = false)),
            SpeechText.segments("Don't Stop Me Now ค่ะ"),
        )
    }

    @Test fun `digits stay with the Thai voice`() {
        assertEquals(
            listOf(Segment("ตั้งปลุก 6 โมงครึ่ง ให้แล้วค่ะ", latin = false)),
            SpeechText.segments("ตั้งปลุก 6 โมงครึ่ง ให้แล้วค่ะ"),
        )
    }

    @Test fun `a single stray letter is not worth a voice switch`() {
        assertEquals(
            listOf(Segment("ค้นหา a ให้แล้วค่ะ", latin = false)),
            SpeechText.segments("ค้นหา a ให้แล้วค่ะ"),
        )
    }

    @Test fun `prepare then segments leaves nothing Latin for a known name`() {
        val text = SpeechText.prepare("สวัสดีค่ะ นี่คือเสียงของ Archangel")
        assertEquals(listOf(Segment("สวัสดีค่ะ นี่คือเสียงของ อาร์คแองเจิล", latin = false)), SpeechText.segments(text))
    }
}
