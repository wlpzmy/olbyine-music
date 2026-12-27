package com.olbyine.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLyricsTest {
    @Test
    fun timedLrcIsPreservedAndTranslationStaysOnSameTimeline() {
        val lyrics = StoredLyrics(
            lyrics = "[00:01.00]第一行\n[00:02.50]第二行",
            translationLyrics = "[00:01.00]First line\n[00:02.50]Second line",
            source = "netease",
            format = "lrc-line",
        )
        val payload = DownloadLyrics.format(lyrics)
        assertEquals(
            "[00:01.00]第一行\n[00:01.00]First line\n[00:02.50]第二行\n[00:02.50]Second line",
            payload?.text,
        )
        assertTrue(payload?.timed == true)
    }

    @Test
    fun wordLevelYrcFallsBackToLineTimedLrc() {
        val lyrics = StoredLyrics(
            lyrics = "",
            wordLyrics = "[1500,2100]<0,300,0>你<300,300,0>好\n[4000,1800]<0,200,0>世界",
            source = "netease",
            format = "yrc",
        )
        val payload = DownloadLyrics.format(lyrics)
        assertEquals("[00:01.50]你好\n[00:04.00]世界", payload?.text)
        assertTrue(payload?.timed == true)
    }

    @Test
    fun timedWordLyricsPreferredOverPlainLineLyrics() {
        val lyrics = StoredLyrics(
            lyrics = "纯文本第一行\n纯文本第二行",
            wordLyrics = "[2000,1000]<0,500,0>With<500,500,0>time",
            source = "kuwo",
            format = "yrc",
        )
        val payload = DownloadLyrics.format(lyrics)
        assertEquals("[00:02.00]Withtime", payload?.text)
        assertTrue(payload?.timed == true)
    }

    @Test
    fun plainTextFallbackWhenNoTimedLyricsAvailable() {
        val lyrics = StoredLyrics(
            lyrics = "没有时间轴的第一行\n没有时间轴的第二行",
            source = "netease",
            format = "plain",
        )
        val payload = DownloadLyrics.format(lyrics)
        assertEquals("没有时间轴的第一行\n没有时间轴的第二行", payload?.text)
        assertFalse(payload?.timed == true)
    }

    @Test
    fun blankOrMissingLyricsReturnsNull() {
        assertNull(DownloadLyrics.format(null))
        assertNull(DownloadLyrics.format(StoredLyrics(source = "netease", format = "plain", instrumental = true)))
    }
}