package com.example.pavementquality.domain

data class KinematicFix(
    val latitude: Double,
    val longitude: Double,
    val speedMetersPerSecond: Float,
    val speedAccuracyMetersPerSecond: Float,
    val timestampMs: Long
) {
    init {
        if (speedMetersPerSecond < 0f) throw DomainConstraintException("Velocidade negativa: $speedMetersPerSecond")
        if (speedAccuracyMetersPerSecond <= 0f) throw DomainConstraintException("Acuracia de velocidade invalida: $speedAccuracyMetersPerSecond")
        if (latitude < -90.0 || latitude > 90.0) throw DomainConstraintException("Latitude invalida: $latitude")
        if (longitude < -180.0 || longitude > 180.0) throw DomainConstraintException("Longitude invalida: $longitude")
    }
}

data class VibrationSample(
    val zAcceleration: Float,
    val accuracy: Int,
    val timestampMs: Long
) {
    init {
        if (accuracy < 0) throw DomainConstraintException("Acuracia do sensor invalida: $accuracy")
    }
}

enum class RoadAnomalyLabel(
    val csvCode: String,
    val displayName: String,
    val isPavementDefect: Boolean
) {
    NONE("NONE", "Normal", false),
    POTHOLE("POTHOLE", "Buraco", true),
    SPEED_BUMP("SPEED_BUMP", "Lombada", false),
    ROUGH_PATCH("ROUGH_PATCH", "Pista Irregular", true);

    companion object {
        fun fromCsv(raw: String?): RoadAnomalyLabel {
            if (raw.isNullOrBlank()) return NONE
            return entries.firstOrNull { it.csvCode.equals(raw.trim(), ignoreCase = true) } ?: NONE
        }
    }
}

data class ManualRoadReport(
    val id: Long,
    val label: RoadAnomalyLabel,
    val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMetersPerSecond: Float,
    val peakZAccel: Float,
    val normalizedResidual: Float
) {
    init {
        if (label == RoadAnomalyLabel.NONE) {
            throw DomainConstraintException("Reporte manual não pode ter rótulo NONE")
        }
        if (speedMetersPerSecond < 0f) {
            throw DomainConstraintException("Velocidade negativa em reporte manual: $speedMetersPerSecond")
        }
        if (latitude < -90.0 || latitude > 90.0) {
            throw DomainConstraintException("Latitude inválida em reporte manual: $latitude")
        }
        if (longitude < -180.0 || longitude > 180.0) {
            throw DomainConstraintException("Longitude inválida em reporte manual: $longitude")
        }
    }
}

data class LogEntry(
    val filename: String,
    val savedAt: String,
    val sampleCount: Int,
    val durationFormatted: String,
    val manualReportCount: Int = 0
)

