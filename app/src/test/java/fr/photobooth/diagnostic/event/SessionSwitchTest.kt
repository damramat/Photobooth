package fr.photobooth.diagnostic.event

import fr.photobooth.diagnostic.session.SessionSequence
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SessionSwitchTest {
    @Test fun switchingClearsResumableSessionWithoutDeletingFiles() {
        var now=0L
        var view:SessionSequence.View?=null
        val f=File.createTempFile("booth-switch", ".jpg")
        try {
            val s=SessionSequence({now},{it(Result.success(f))},{_,_,done->done(Result.success(Unit))},{view=it},{})
            s.readiness(true); s.start(listOf(0,5,5)); s.tick()
            assertEquals(listOf(f),s.resultFiles())
            s.stop(allowResume=true); assertTrue(view!!.resumable)
            s.clearResult(); assertFalse(s.resume()); assertTrue(s.resultFiles().isEmpty()); assertTrue(f.exists())
            assertEquals(SessionSequence.Phase.IDLE,view!!.phase)
            s.start(listOf(1,1,1)); assertTrue(s.active)
            assertTrue(runCatching { s.clearResult() }.isFailure)
        } finally { f.delete() }
    }
}
