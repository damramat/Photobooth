package fr.photobooth.diagnostic.session

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SessionSequenceTest {
    private class Harness {
        var time = 0L
        var calls = 0
        var pending: ((Result<File>) -> Unit)? = null
        var commit: ((Result<Unit>) -> Unit)? = null
        lateinit var view: SessionSequence.View
        val manifests = mutableListOf<List<File>>()
        val sequence = SessionSequence({ time }, { callback -> calls++; pending = callback },
            { _, files, callback -> manifests.add(files); commit = callback }, { view = it }, {})
        fun advance(ms: Long) { time += ms; sequence.tick() }
        fun captureOk() { sequence.readiness(false); pending!!(Result.success(File("photo$calls.jpg"))) }
        fun commitOk() { commit!!(Result.success(Unit)) }
        fun start() { sequence.readiness(true); sequence.start() }
    }
    @Test fun threePhotosOnlyAfterSaveAndReadiness() {
        val h = Harness(); h.start()
        assertEquals(5, h.view.countdown)
        repeat(3) { i ->
            h.advance(4999); assertEquals(i,h.calls)
            h.advance(1); assertEquals(i+1,h.calls)
            h.captureOk(); h.advance(10000); assertEquals(i+1,h.calls)
            h.commitOk()
            if(i < 2) { h.advance(10000); assertEquals(i+1,h.calls); h.sequence.readiness(true) }
        }
        assertFalse(h.sequence.active); assertEquals(3,h.view.count)
        assertEquals(listOf(1,2,3), h.manifests.map { it.size })
        h.advance(60000); assertEquals(3,h.calls)
    }
    @Test fun stopCountdownDoesNotShoot() {
        val h=Harness(); h.start(); h.sequence.stop(); h.advance(6000)
        assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun stopDuringCaptureKeepsPhotoWithoutNewShot() {
        val h=Harness(); h.start(); h.advance(5000); h.sequence.stop(); h.captureOk(); h.commitOk()
        h.sequence.readiness(true); h.advance(6000)
        assertEquals(1,h.calls); assertEquals(1,h.view.count); assertFalse(h.sequence.active)
    }
    @Test fun captureFailureNeverRetries() {
        val h=Harness(); h.start(); h.advance(5000); h.pending!!(Result.failure(Exception("USB")))
        h.sequence.readiness(true); h.advance(10000)
        assertEquals(1,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun lostReadinessStopsCountdown() {
        val h=Harness(); h.start(); h.sequence.readiness(false); h.sequence.readiness(true); h.advance(10000)
        assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun indexFailurePreservesCountAndStops() {
        val h=Harness(); h.start(); h.advance(5000); h.captureOk(); h.commit!!(Result.failure(Exception("disk")))
        h.sequence.readiness(true); h.advance(10000)
        assertEquals(1,h.calls); assertEquals(1,h.view.count); assertFalse(h.sequence.active)
    }
    @Test fun waitForReadyTimesOut() {
        val h=Harness(); h.start(); h.advance(5000); h.captureOk(); h.commitOk(); h.advance(20001)
        assertEquals(1,h.calls); assertFalse(h.sequence.active)
    }
}
