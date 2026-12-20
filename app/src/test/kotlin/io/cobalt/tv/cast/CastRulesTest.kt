package io.cobalt.tv.cast

import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastUiTest {
    @Test
    fun `connected names the device`() {
        assertEquals(CastUi.Connected("Living room"), CastUi.of(CastState.CONNECTED, "Living room"))
        assertEquals(CastUi.Connected("TV"), CastUi.of(CastState.CONNECTED, null))
    }

    @Test
    fun `not connected says whether anything is near`() {
        assertEquals(CastUi.Idle(nearby = true), CastUi.of(CastState.NOT_CONNECTED, null))
        assertEquals(CastUi.Idle(nearby = false), CastUi.of(CastState.NO_DEVICES_AVAILABLE, null))
        assertEquals(CastUi.Connecting, CastUi.of(CastState.CONNECTING, null))
    }
}

class RemoteEventTest {
    @Test
    fun `playing, finished and failed are what the player hears`() {
        assertEquals(RemoteEvent.PLAYING, RemoteEvent.of(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_NONE))
        assertEquals(RemoteEvent.ENDED, RemoteEvent.of(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED))
        assertEquals(RemoteEvent.FAILED, RemoteEvent.of(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_ERROR))
    }

    @Test
    fun `buffering, pausing and being replaced change nothing`() {
        assertNull(RemoteEvent.of(MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.IDLE_REASON_NONE))
        assertNull(RemoteEvent.of(MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.IDLE_REASON_NONE))
        assertNull(RemoteEvent.of(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_INTERRUPTED))
        assertNull(RemoteEvent.of(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_CANCELED))
    }
}

class CastFormatTest {
    @Test
    fun `HLS by path or query`() {
        assertEquals("application/x-mpegURL", CastFormat.contentType("http://s/live/1/index.m3u8?token=x"))
        assertEquals("application/x-mpegURL", CastFormat.contentType("http://s/play?stream=1&extension=m3u8"))
    }

    @Test
    fun `files by extension, ignoring the query`() {
        assertEquals("video/mp4", CastFormat.contentType("http://s/movie/42.MP4?play_token=abc"))
        assertEquals("video/x-matroska", CastFormat.contentType("http://s/movie/42.mkv"))
        assertEquals("application/dash+xml", CastFormat.contentType("http://s/m/manifest.mpd"))
    }

    @Test
    fun `anything else from an IPTV server is MPEG-TS`() {
        assertEquals("video/mp2t", CastFormat.contentType("http://s/live/user/pass/123.ts"))
        assertEquals("video/mp2t", CastFormat.contentType("http://s:8080/ch/123?play_token=x"))
    }
}
