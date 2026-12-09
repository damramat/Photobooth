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
        fun start(review: Long = 0) { sequence.readiness(true); sequence.start(reviewMillis = review) }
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
    @Test fun guestReviewDoesNotOverlapNextCountdown() {
        val h = Harness(); h.start(2000); h.advance(5000); h.captureOk(); h.commitOk()
        assertEquals(SessionSequence.Phase.REVIEW,h.view.phase)
        assertEquals(null,h.view.countdown)
        h.sequence.readiness(true); h.advance(1999)
        assertEquals(SessionSequence.Phase.REVIEW,h.view.phase); assertEquals(1,h.calls)
        h.advance(1); assertEquals(5,h.view.countdown)
        h.advance(4999); assertEquals(1,h.calls)
        h.advance(1); assertEquals(2,h.calls)
    }
    @Test fun guestReviewWaitsForCameraIfNotReady() {
        val h=Harness(); h.start(2000); h.advance(5000); h.captureOk(); h.commitOk(); h.advance(2000)
        assertEquals(SessionSequence.Phase.WAIT_READY,h.view.phase)
        h.advance(10000); assertEquals(1,h.calls)
        h.sequence.readiness(true); assertEquals(5,h.view.countdown)
    }
    @Test fun cancellationDuringGuestReviewNeverShootsAgain() {
        val h=Harness(); h.start(2000); h.advance(5000); h.captureOk(); h.commitOk()
        h.sequence.stop(); h.sequence.readiness(true); h.advance(30000)
        assertEquals(1,h.calls); assertFalse(h.sequence.active); assertFalse(h.view.successful)
    }
    @Test fun guestSessionCompletesOnlyAfterAllIndexesSaved() {
        val h=Harness(); h.start(2000)
        val id=h.view.sessionId
        repeat(3) { i ->
            h.advance(5000); h.captureOk(); assertFalse(h.view.successful); h.commitOk()
            if(i<2) { h.sequence.readiness(true); h.advance(2000) }
        }
        assertEquals(SessionSequence.Phase.FINISHED,h.view.phase)
        assertEquals(true,h.view.successful); assertEquals(id,h.view.sessionId); assertEquals(3,h.view.count)
        h.sequence.readiness(true); h.sequence.start(reviewMillis=2000)
        assertEquals(false,id==h.view.sessionId); assertEquals(false,h.view.successful)
    }
    @Test fun classicUsesThreeIndependentDelays() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(5,3,3),2000)
        for ((i,seconds) in listOf(5,3,3).withIndex()) {
            assertEquals(seconds,h.view.countdown)
            h.advance(seconds*1000L-1); assertEquals(i,h.calls)
            h.advance(1); assertEquals(i+1,h.calls)
            h.captureOk(); h.commitOk()
            if(i<2) { h.sequence.readiness(true); h.advance(2000) }
        }
        assertTrue(h.view.successful)
    }
    @Test fun fastZeroDelayWaitsForSaveAndCamera() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(2,0,0))
        h.advance(1999); assertEquals(0,h.calls); h.advance(1)
        repeat(3) { i ->
            assertEquals(i+1,h.calls); h.captureOk()
            h.advance(3000); assertEquals(i+1,h.calls); h.commitOk()
            if(i<2) {
                assertEquals(SessionSequence.Phase.WAIT_READY,h.view.phase)
                h.advance(1000); assertEquals(i+1,h.calls)
                h.sequence.readiness(true); assertEquals(null,h.view.countdown)
                h.advance(0)
            }
        }
        assertTrue(h.view.successful); assertEquals(3,h.calls)
    }
    @Test fun cancelZeroDelayBeforeTickDoesNotShoot() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0))
        h.sequence.stop(); h.advance(100); assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun readinessLostAtZeroDelayDoesNotShoot() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0))
        h.sequence.readiness(false); h.advance(100); assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun settingsAreSnapshottedForActiveSession() {
        val h=Harness(); val delays=mutableListOf(2,0,1)
        h.sequence.readiness(true); h.sequence.start(delays); delays[1]=30
        h.advance(2000); h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        assertEquals(null,h.view.countdown); h.advance(0); assertEquals(2,h.calls)
    }
    @Test fun flashWaitsForDisplayAndPreExposureHold() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),flash=true)
        h.advance(0); assertEquals(SessionSequence.Phase.FLASH,h.view.phase)
        h.advance(600); assertEquals(0,h.calls)
        h.sequence.flashReady(h.view.sessionId,1); h.advance(119); assertEquals(0,h.calls)
        h.advance(1); assertEquals(1,h.calls); assertEquals(SessionSequence.Phase.CAPTURING,h.view.phase)
    }
    @Test fun flashTimeoutDoesNotShoot() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),flash=true)
        h.advance(0); h.advance(3000); assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun flashReadinessLostDoesNotShoot() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),flash=true)
        h.advance(0); h.sequence.flashReady(h.view.sessionId,1); h.sequence.readiness(false); h.advance(500)
        assertEquals(0,h.calls); assertFalse(h.sequence.active)
    }
    @Test fun cancelFlashNeverShootsAndAllowsExplicitResume() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),flash=true)
        h.advance(0); val id=h.view.sessionId; h.sequence.stop(allowResume=true)
        h.sequence.flashReady(id,1); h.advance(1000); assertEquals(0,h.calls); assertTrue(h.view.resumable)
        assertTrue(h.sequence.resume()); h.advance(0); assertEquals(id,h.view.sessionId)
        h.sequence.flashReady(id,1); h.advance(120); assertEquals(1,h.calls)
    }
    @Test fun flashRejectsStaleConfirmation() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),flash=true)
        h.advance(0); val id=h.view.sessionId
        h.sequence.flashReady("wrong-id",1); h.sequence.flashReady(id,2); h.advance(1500); assertEquals(0,h.calls)
        h.sequence.flashReady(id,1); h.advance(120); assertEquals(1,h.calls)
    }
    @Test fun resumePreservesSessionAndOnlyShootsMissingPhotos() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(1,2,3))
        val id=h.view.sessionId; h.advance(1000); h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        h.sequence.stop(allowResume=true); assertTrue(h.view.resumable); assertEquals(1,h.view.count)
        h.advance(60000); assertEquals(1,h.calls); assertTrue(h.sequence.resume()); assertEquals(id,h.view.sessionId); assertEquals(2,h.view.countdown)
        h.advance(2000); h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        h.advance(3000); h.captureOk(); h.commitOk(); assertTrue(h.view.successful)
        assertEquals(3,h.calls); assertEquals(listOf(1,2,3),h.manifests.map{it.size})
    }
    @Test fun resumeAfterInFlightCaptureWaitsForSavedIndex() {
        val h=Harness(); h.start(); h.advance(5000); h.sequence.stop(allowResume=true)
        assertFalse(h.sequence.resume()); h.captureOk(); assertFalse(h.sequence.resume()); h.commitOk()
        assertTrue(h.view.resumable); assertFalse(h.sequence.resume()); h.sequence.readiness(true)
        assertTrue(h.sequence.resume()); assertEquals(1,h.view.count); h.advance(5000); assertEquals(2,h.calls)
    }
    @Test fun uncertainCaptureAndStorageErrorCannotResume() {
        val h=Harness(); h.start(); h.advance(5000); h.sequence.stop(allowResume=true)
        h.pending!!(Result.failure(Exception("USB"))); h.sequence.readiness(true); assertFalse(h.sequence.resume())
        val j=Harness(); j.start(); j.advance(5000); j.sequence.stop(allowResume=true); j.captureOk()
        j.commit!!(Result.failure(Exception("disk"))); j.sequence.readiness(true); assertFalse(j.sequence.resume())
    }
    @Test fun backgroundCancellationCannotResumeEvenAfterGuestStop() {
        val h=Harness(); h.start(); h.advance(5000); h.sequence.stop(allowResume=true)
        h.sequence.stop("Background"); h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        assertFalse(h.view.resumable); assertFalse(h.sequence.resume())
    }
    @Test fun allThreeSavedDuringFinalCancellationStillComplete() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0))
        repeat(3) { i ->
            h.advance(0); if(i==2) h.sequence.stop(allowResume=true)
            h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        }
        assertTrue(h.view.successful); assertFalse(h.view.resumable); assertEquals(3,h.calls)
    }
    @Test fun tenSecondReviewIsHonoredEvenWhenCameraReady() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),10000)
        h.advance(0); h.captureOk(); h.commitOk(); h.sequence.readiness(true)
        h.advance(9999); assertEquals(SessionSequence.Phase.REVIEW,h.view.phase); assertEquals(1,h.calls)
        h.advance(1); assertEquals(SessionSequence.Phase.COUNTDOWN,h.view.phase)
        h.advance(0); assertEquals(2,h.calls)
    }
    @Test fun zeroReviewDoesNotWaitWhenCameraReady() {
        val h=Harness(); h.sequence.readiness(true); h.sequence.start(listOf(0,0,0),0)
        h.advance(0); h.captureOk(); h.sequence.readiness(true); h.commitOk()
        assertEquals(SessionSequence.Phase.COUNTDOWN,h.view.phase)
        h.advance(0); assertEquals(2,h.calls)
    }
    @Test fun rejectsReviewOverTenSeconds() {
        val h=Harness(); h.sequence.readiness(true)
        assertTrue(runCatching { h.sequence.start(listOf(0,0,0),10001) }.isFailure)
        assertEquals(0,h.calls)
    }
}
