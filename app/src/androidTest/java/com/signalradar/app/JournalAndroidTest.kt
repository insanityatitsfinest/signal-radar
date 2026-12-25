package com.signalradar.app

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signalradar.app.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class JournalAndroidTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val row = Reading(0, "a", "Office", "Wi-Fi", -62, "No flag", false, 5L)
    private val visit = Visit("Home", 5L, "Evening", 1)

    @Test fun transactionalStorageAndExpiry() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ctx, JournalDb::class.java).build()
        try {
            val dao = db.journal()
            val id = dao.save(visit, listOf(row))
            dao.put(Nickname("Home", "test", "TV"))
            assertTrue(dao.names("Work").first().isEmpty())
            assertEquals("TV", dao.names("Home").first().single().label)
            assertEquals(row.copy(visitId = id), dao.rows(id).single())
            assertTrue(runCatching { dao.save(visit, listOf(row, row)) }.isFailure)
            assertEquals(1, dao.visits("Home").first().size)
            val work = dao.save(visit.copy(profile = "Work", saved = 15L), listOf(row))
            dao.prune(10L)
            assertTrue(dao.rows(id).isEmpty())
            assertEquals(1, dao.rows(work).size)
            dao.clear("Work")
            assertTrue(dao.rows(work).isEmpty())
        } finally { db.close() }
    }

    @Test fun pdfCanBeOpenedWithThreePages() {
        val file = File.createTempFile("journal", ".pdf", ctx.cacheDir)
        try {
            file.outputStream().use { Report(visit, null, List(33) { Change(row, "Observed") }).pdf(it) }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                assertEquals(3, pdf.pageCount)
            }
        } finally { file.delete() }
    }
}
