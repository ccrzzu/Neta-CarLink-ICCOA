package com.miauto.app

import org.junit.Assert.*
import org.junit.Test

class CastTraceTest {
    @Test fun serialPermissionErrorsAreRedacted() {
        assertEquals("usb.permissionDenied", CastTrace.classify(
            "E/AOAConnectManager: java.lang.SecurityException: User has not given 10291/com.miauto.app permission to access device /dev/bus/usb/002/002"))
        assertEquals("usb.serialRead", CastTrace.classify(
            "E/AOAConnectManager: at android.hardware.usb.UsbDevice.getSerialNumber(UsbDevice.java:157)"))
    }

    @Test fun privatePayloadAndUnrelatedTagsAreExcluded() {
        assertNull(CastTrace.classify("I/Other: MEDIA_PAUSE"))
        assertNull(CastTrace.classify("I/UCar_Audio: contact=12345"))
        assertEquals("sendKeyEvent MEDIA_PAUSE", CastTrace.classify(
            "I/UCar_Audio: sendKeyEvent KEY_CODE_MEDIA_PAUSE contact=12345"))
        assertEquals("startAccessoryMode", CastTrace.classify("W/easylog_USB: startAccessoryMode serial=abc"))
    }

    @Test fun usbFailureIsDistinctFromTrafficAndDoesNotLeakPayloads() {
        assertEquals("bulkTransfer", CastTrace.classify("D/AOAHostSetup: bulkTransferOut begin,len: 82"))
        assertEquals("retry bulkTransferIn error", CastTrace.classify(
            "E/easylog_AOAHostSetup: retry bulkTransferIn error, ret = -1 device=private"))
        assertEquals("wait reconnect usb device timeout", CastTrace.classify(
            "E/UCar_AOA: wait reconnect usb device timeout."))
        assertEquals("resetDevice", CastTrace.classify("I/AOAHostSetup: resetDevice name=private"))
    }

    @Test fun localPlayerCallsAreSeparateFromKeysAndStreamCommands() {
        assertEquals("player.pause usage=1", CastTrace.classify("I/AudioPlayer@42: pause, usage: 1"))
        assertEquals("player.pause usage=1", CastTrace.classify("D/AudioPlayer: pause, usage: 1 private"))
        assertEquals("player.resume usage=12", CastTrace.classify("D/easylog_AudioPlayer: resume, usage: 12"))
        assertEquals("player.pausePlayer streams=STREAM_CAST_MUSIC",
            CastTrace.classify("D/UCar_AudioPlayerMgr: pausePlayer, audioType: STREAM_CAST_MUSIC"))
        assertNull(CastTrace.classify("D/AudioPlayer: pause, usage: 123456"))
        assertNull(CastTrace.classify("D/Other: pause, usage: 1"))
    }

    @Test fun focusAndDropRetainOnlyKnownTypesAndValues() {
        assertEquals("player.focus change=-2 streams=STREAM_CAST_MUSIC,STREAM_TTS",
            CastTrace.classify("D/AudioPlayerMgr: onAudioFocusChange, audioTypes: [STREAM_CAST_MUSIC, STREAM_TTS] new focus: -2"))
        assertEquals("player.dropNoFocus streams=unknown",
            CastTrace.classify("W/AudioPlayerMgr: no focus, drop data, type = STREAM_SECRET id=123"))
        assertEquals("player.dropCooldown streams=unknown",
            CastTrace.classify("D/AudioPlayerMgr: we should drop audio data if the last focus loss time is less than 2000"))
    }
}
