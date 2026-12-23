package com.signalradar.app.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClassifierTest {

    private fun kinds(vendor: String) = Classifier.vendorFlags(vendor).map { it.kind }.toSet()

    @Test
    fun everydayMakersAreNotFlagged() {
        listOf(
            "Samsung Electronics Co. Ltd.", "Samsung Electronics Co.,Ltd", "LG Electronics", "Sony Corporation",
            "Carlo Gavazzi Ltd", "Arlotto Comnet, Inc.", "Align Engineering LLC", "Opelcomm Inc.",
            "Shenzhen Hengyi Technology Co., LTD", "Qblinks", "enblink", "Vutility Inc.", "Netgenetech.co.,ltd.",
            "BIOROWER Handelsagentur GmbH", "Wyzelink Systems Inc.", "Milestone AV Technologies LLC",
            "WatchGuard Technologies, Inc.", "Hanwha NxMD (Thailand) Co., Ltd.",
        ).forEach { assertEquals("$it should not be flagged", emptySet<ThreatKind>(), kinds(it)) }
    }

    @Test
    fun cameraAndPoliceMakersStillFlagged() {
        assertTrue(ThreatKind.CAMERA in kinds("Hangzhou Hikvision Digital Technology Co.,Ltd."))
        assertTrue(ThreatKind.CAMERA in kinds("Ring LLC"))
        assertTrue(ThreatKind.CAMERA in kinds("Arlo Technology"))
        assertTrue(ThreatKind.CAMERA in kinds("Wyze Labs Inc"))
        assertTrue(ThreatKind.CAMERA in kinds("Zhejiang Dahua Technology Co., Ltd."))
        assertTrue(ThreatKind.BODY_CAM in kinds("Axon Enterprise, Inc."))
        assertTrue(ThreatKind.BODY_CAM in kinds("WatchGuard Video"))
        assertTrue(ThreatKind.FLOCK in kinds("Flock Safety"))
        assertTrue(ThreatKind.SMART_GLASSES in kinds("Luxottica Group S.p.A"))
    }

    @Test
    fun brandNamesMustStartAWord() {
        assertTrue(Classifier.textFlags("Carlos iPhone").none { it.kind == ThreatKind.CAMERA })
        assertTrue(Classifier.textFlags("Arlo-1234").any { it.kind == ThreatKind.CAMERA })
        assertTrue(Classifier.textFlags("WyzeCam_5G").any { it.kind == ThreatKind.CAMERA })
    }

    /** Runs every maker rule over the bundled maker lists, so a too-loose rule can't slip back in. */
    @Test
    fun bundledMakerListsHaveFewCameraHits() {
        for ((file, limit) in listOf("oui.txt" to 60, "companies.txt" to 20)) {
            val names = File("src/main/assets/$file").readLines()
                .mapNotNull { l -> l.indexOf('\t').takeIf { it > 0 }?.let { l.substring(it + 1) } }
                .toSet()
            val cams = names.filter { ThreatKind.CAMERA in kinds(it) || ThreatKind.HIDDEN_CAMERA in kinds(it) }
            assertTrue("$file: ${cams.size} makers flagged as cameras, e.g. ${cams.take(15)}", cams.size <= limit)
        }
    }
}
