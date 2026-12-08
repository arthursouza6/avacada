package com.example.pavementquality.domain

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Testes da marcação manual em campo ("Botão estilo Waze") e retrocompatibilidade do CSV.
 */
class GroundTruthMarkerTest {

    @Test
    fun `report captura pico de vibracao recente compensando tempo de reacao humana`() {
        val trackRecord = TrackRecord(capacity = 100)
        // Simula amostras dos últimos 2s: impacto de buraco 1.2s antes do clique humano
        trackRecord.addSample(VibrationSample(0.3f, 3, 10_000L))
        trackRecord.addSample(VibrationSample(16.8f, 3, 10_800L)) // pico do buraco
        trackRecord.addSample(VibrationSample(0.5f, 3, 11_500L))

        val marker = GroundTruthMarker(historyCapacity = 50, activeWindowMs = 1500L, reactionLookbackMs = 2000L)
        val fix = KinematicFix(-21.245, -45.001, 14.0f, 0.5f, 12_000L)
        val recon = ReconciledSample(0.5f, 14.0f, 9.8f, 45.2f, true)

        val report = marker.report(
            label = RoadAnomalyLabel.POTHOLE,
            fix = fix,
            trackRecord = trackRecord,
            latestReconciliation = recon,
            nowMs = 12_000L
        )

        assertEquals(RoadAnomalyLabel.POTHOLE, report.label)
        assertEquals(16.8f, report.peakZAccel, 0.001f)
        assertEquals(45.2f, report.normalizedResidual, 0.001f)
        assertEquals(RoadAnomalyLabel.POTHOLE, marker.currentCsvLabel(12_500L))
        assertEquals(RoadAnomalyLabel.POTHOLE, marker.currentCsvLabel(13_500L))
        assertEquals(RoadAnomalyLabel.NONE, marker.currentCsvLabel(13_501L))
    }

    @Test
    fun `undoLast remove ultima marcacao e desativa rotulo imediato`() {
        val marker = GroundTruthMarker()
        marker.report(RoadAnomalyLabel.POTHOLE, null, null, null, nowMs = 5000L)
        assertEquals(1, marker.totalCount())
        assertEquals(RoadAnomalyLabel.POTHOLE, marker.currentCsvLabel(5500L))

        val removed = marker.undoLast()
        assertNotNull(removed)
        assertEquals(0, marker.totalCount())
        assertEquals(RoadAnomalyLabel.NONE, marker.currentCsvLabel(5500L))
    }

    @Test
    fun `historico de marcacoes mantem memoria constante O(1)`() {
        val marker = GroundTruthMarker(historyCapacity = 10)
        for (i in 1..25) {
            marker.report(RoadAnomalyLabel.POTHOLE, null, null, null, nowMs = i * 1000L)
        }
        assertEquals(10, marker.totalCount())
        assertEquals(16L, marker.getReportsDefensiveCopy().first().id)
    }

    @Test
    fun `TelemetryReplay le logs antigos de 7 colunas e novos de 8 colunas com manual_label`() {
        val replay = TelemetryReplay()

        val legacyCsv = """
            timestamp,z_accel,accuracy,lat,lon,speed,speed_acc
            1000,0.4,3,-21.24,-45.00,10.0,0.5
        """.trimIndent()
        val legacyFrames = replay.parseCsv(ByteArrayInputStream(legacyCsv.toByteArray()))
        assertEquals(1, legacyFrames.size)
        assertEquals(RoadAnomalyLabel.NONE, legacyFrames[0].manualLabel)

        val newCsv = """
            timestamp,z_accel,accuracy,lat,lon,speed,speed_acc,manual_label
            1000,0.4,3,-21.24,-45.00,10.0,0.5,NONE
            1050,15.2,3,-21.24,-45.00,10.0,0.5,POTHOLE
            1100,8.1,3,-21.24,-45.00,4.0,0.5,SPEED_BUMP
        """.trimIndent()
        val newFrames = replay.parseCsv(ByteArrayInputStream(newCsv.toByteArray()))
        assertEquals(3, newFrames.size)
        assertEquals(RoadAnomalyLabel.NONE, newFrames[0].manualLabel)
        assertEquals(RoadAnomalyLabel.POTHOLE, newFrames[1].manualLabel)
        assertEquals(RoadAnomalyLabel.SPEED_BUMP, newFrames[2].manualLabel)
    }
}
