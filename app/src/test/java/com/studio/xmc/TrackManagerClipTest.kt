package com.studio.xmc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackManagerClipTest {

    @Test
    fun pasteCreatesNewClipWithIndependentNotes() {
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val source = manager.addClip(track.id, 0f, 2f)!!
        source.notes.add(TrackManager.ClipNote(pitch = 60, startStep = 1f, lengthSteps = 2f))

        assertTrue(manager.copyClip(source.id))
        source.notes[0].pitch = 62
        val pasted = manager.pasteClip(track.id, 4f)!!

        assertNotEquals(source.id, pasted.id)
        assertEquals(2f, pasted.lengthBars)
        assertEquals(60, pasted.notes.single().pitch)
        assertEquals("Clip 1 Copy", pasted.name)
    }

    @Test
    fun copiedClipCannotPasteOverAnExistingClipAndMutedNotesDoNotStart() {
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val source = manager.addClip(track.id, 0f)!!
        source.notes.add(TrackManager.ClipNote(pitch = 60, startStep = 0f, lengthSteps = 2f))

        assertTrue(manager.copyClip(source.id))
        assertTrue(manager.setClipMuted(source.id, true))
        assertFalse(manager.notesStartingAt(0).contains(0 to 60))
        assertEquals(null, manager.pasteClip(track.id, 0f))
        assertNotEquals(null, manager.pasteClip(track.id, 4f))
    }

    @Test
    fun noteEndingPastClipBoundaryIsReleasedAtClipEnd() {
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val clip = manager.addClip(track.id, 0f, 1f)!!
        clip.notes.add(TrackManager.ClipNote(pitch = 60, startStep = 14f, lengthSteps = 8f))

        assertTrue(manager.notesActiveAt(15).contains(0 to 60))
        assertFalse(manager.notesActiveAt(16).contains(0 to 60))
        assertFalse(manager.notesEndingAt(15).contains(0 to 60))
        assertTrue(manager.notesEndingAt(16).contains(0 to 60))
    }
}
