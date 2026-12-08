package com.example.pavementquality.data

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.pavementquality.domain.KinematicFix
import com.example.pavementquality.domain.VibrationSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class GpsStatusInfo(
    val isGpsEnabled: Boolean = false,
    val totalSatellites: Int = 0,
    val satellitesUsedInFix: Int = 0,
    val statusMessage: String = "Iniciando GPS..."
)

/**
 * Capacidade 4: Gerenciador de Aquisição de Hardware real otimizado para operação Offline.
 *
 * Prioridade estrita:
 * 1. `LocationManager.GPS_PROVIDER` (GNSS direto + velocidade Doppler nativa dos satélites).
 * 2. Fallback assistido local (`FUSED_PROVIDER` em API 31+) SOMENTE enquanto não há fix GNSS direto recente (< 5s),
 *    evitando travamento em ambientes fechados sem poluir leituras rodoviárias ou gerar velocidades espúrias.
 */
class HardwareSensorManager(private val context: Context) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _latestVibration = MutableStateFlow<VibrationSample?>(null)
    val latestVibration: StateFlow<VibrationSample?> = _latestVibration

    private val _latestFix = MutableStateFlow<KinematicFix?>(null)
    val latestFix: StateFlow<KinematicFix?> = _latestFix

    private val _gpsStatus = MutableStateFlow(GpsStatusInfo())
    val gpsStatus: StateFlow<GpsStatusInfo> = _gpsStatus

    private val _currentSamplingPeriodMs = MutableStateFlow(50L)
    val currentSamplingPeriodMs: StateFlow<Long> = _currentSamplingPeriodMs

    private var isSensorRegistered: Boolean = false
    private var isLocationRegistered: Boolean = false
    private var isProvidersReceiverRegistered: Boolean = false

    private var lastGpsLocation: Location? = null
    private var lastDirectGpsRealtimeMs: Long = 0L
    private var gnssStatusCallback: GnssStatus.Callback? = null

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            try {
                if (event?.sensor?.type == Sensor.TYPE_LINEAR_ACCELERATION) {
                    val zAccel = event.values[2]
                    val mappedAccuracy = if (event.accuracy <= 0) 1 else event.accuracy

                    _latestVibration.value = VibrationSample(
                        zAcceleration = zAccel,
                        accuracy = mappedAccuracy,
                        timestampMs = System.currentTimeMillis()
                    )
                }
            } catch (e: Exception) {
                Log.e("HWManager", "Error in sensorListener", e)
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val gpsLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            processDirectGpsLocation(location)
        }

        override fun onProviderEnabled(provider: String) {
            Log.d("HWManager", "Provedor habilitado pelo usuário: $provider")
            refreshGpsProviderMessage()
        }

        override fun onProviderDisabled(provider: String) {
            Log.w("HWManager", "Provedor desabilitado pelo usuário: $provider")
            refreshGpsProviderMessage()
        }

        @Deprecated("Deprecated in Android API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val assistedLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            // Só utiliza posição assistida se o GNSS direto NÃO tiver produzido fix nos últimos 5s
            val nowElapsed = SystemClock.elapsedRealtime()
            val hasFreshDirectGps = lastDirectGpsRealtimeMs > 0L && (nowElapsed - lastDirectGpsRealtimeMs) <= 5_000L
            if (hasFreshDirectGps) return

            // Descarta apenas saltos extremamente imprecisos (> 150 m)
            if (location.hasAccuracy() && location.accuracy > 150f) return

            val speed = if (location.hasSpeed() && !location.speed.isNaN() && location.speed >= 0f) {
                location.speed
            } else {
                0f // Nunca calcula delta_d/delta_t em posição assistida para evitar picos falsos
            }
            val speedAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy() && location.speedAccuracyMetersPerSecond > 0f) {
                location.speedAccuracyMetersPerSecond
            } else {
                if (location.hasAccuracy()) (location.accuracy * 0.1f).coerceIn(0.8f, 3.0f) else 2.0f
            }

            try {
                _latestFix.value = KinematicFix(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    speedMetersPerSecond = speed,
                    speedAccuracyMetersPerSecond = speedAcc,
                    timestampMs = System.currentTimeMillis()
                )
                val current = _gpsStatus.value
                val satInfo = if (current.totalSatellites > 0) "${current.satellitesUsedInFix}/${current.totalSatellites} sat." else "ambiente interno"
                _gpsStatus.value = current.copy(
                    isGpsEnabled = isGpsProviderEnabled(),
                    statusMessage = "📡 Posição assistida ($satInfo) • buscando GNSS direto"
                )
            } catch (e: Exception) {
                Log.e("HWManager", "Erro ao processar posição assistida", e)
            }
        }
    }

    private val providersChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                Log.d("HWManager", "Estado de provedores de localização alterado; atualizando...")
                refreshGpsProviderMessage()
            }
        }
    }

    private fun processDirectGpsLocation(location: Location) {
        try {
            val provider = location.provider ?: ""
            Log.d("HWManager", "Location update de $provider: lat=${location.latitude}, lon=${location.longitude}, hasSpeed=${location.hasSpeed()}, speed=${location.speed}")

            var speed = 0f
            var speedAcc = if (location.hasAccuracy()) (location.accuracy * 0.1f).coerceAtLeast(0.5f) else 1.5f

            // 1. Velocidade Doppler nativa do chip GPS
            if (location.hasSpeed()) {
                val locSpeed = location.speed
                if (!locSpeed.isNaN() && locSpeed >= 0f) {
                    speed = locSpeed
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
                    val locSpeedAcc = location.speedAccuracyMetersPerSecond
                    if (!locSpeedAcc.isNaN() && locSpeedAcc > 0f) {
                        speedAcc = locSpeedAcc
                    }
                }
            } else {
                // 2. Fallback por distância SOMENTE no GPS direto quando o chip não informar Doppler
                val prev = lastGpsLocation
                if (prev != null) {
                    val dtSec = (location.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1_000_000_000f
                    if (dtSec in 0.5f..10.0f) {
                        val dist = location.distanceTo(prev)
                        val noiseMargin = if (location.hasAccuracy()) location.accuracy.coerceAtLeast(2.0f) else 3.0f
                        if (dist > noiseMargin) {
                            val calcSpeed = dist / dtSec
                            if (!calcSpeed.isNaN() && !calcSpeed.isInfinite() && calcSpeed >= 0f) {
                                speed = calcSpeed
                            }
                        } else {
                            speed = 0f
                        }
                    }
                }
            }

            lastGpsLocation = location
            lastDirectGpsRealtimeMs = SystemClock.elapsedRealtime()

            _latestFix.value = KinematicFix(
                latitude = location.latitude,
                longitude = location.longitude,
                speedMetersPerSecond = speed,
                speedAccuracyMetersPerSecond = speedAcc,
                timestampMs = System.currentTimeMillis()
            )

            val current = _gpsStatus.value
            _gpsStatus.value = current.copy(
                isGpsEnabled = true,
                statusMessage = if (current.satellitesUsedInFix > 0) {
                    "🛰️ Fix GNSS Ativo: ${current.satellitesUsedInFix}/${current.totalSatellites} satélites"
                } else {
                    "🛰️ Fix GNSS Ativo (GPS Travado)"
                }
            )
        } catch (e: Exception) {
            Log.e("HWManager", "Error processing location", e)
        }
    }

    private fun refreshGpsProviderMessage() {
        val enabled = isGpsProviderEnabled()
        val cur = _gpsStatus.value
        val msg = when {
            !enabled -> "⚠️ Localização desativada no tablet (ative para iniciar GPS)"
            cur.satellitesUsedInFix >= 4 -> "🛰️ Fix GNSS Ativo: ${cur.satellitesUsedInFix}/${cur.totalSatellites} satélites"
            cur.totalSatellites > 0 -> "🛰️ ${cur.totalSatellites} satélites visíveis (${cur.satellitesUsedInFix} no fix)..."
            else -> "⏳ Buscando satélites GNSS (necessário céu aberto)..."
        }
        _gpsStatus.value = cur.copy(isGpsEnabled = enabled, statusMessage = msg)
    }

    fun isGpsProviderEnabled(): Boolean {
        return try {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun startAcquisition(scope: CoroutineScope) {
        // Garante idempotência caso startAcquisition seja chamado mais de uma vez
        unregisterLocationListenersOnly()
        registerAccelerometer(_currentSamplingPeriodMs.value)

        val mainLooper = Looper.getMainLooper()
        val gpsEnabled = isGpsProviderEnabled()

        _gpsStatus.value = GpsStatusInfo(
            isGpsEnabled = gpsEnabled,
            statusMessage = if (!gpsEnabled) {
                "⚠️ Localização desativada no tablet (aguardando ativar...)"
            } else {
                "⏳ Buscando satélites (necessário céu aberto offline)..."
            }
        )

        if (!isProvidersReceiverRegistered) {
            runCatching {
                val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(providersChangedReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(providersChangedReceiver, filter)
                }
                isProvidersReceiverRegistered = true
            }
        }

        // Registrar monitoramento de satélites GNSS (API 24+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val callback = object : GnssStatus.Callback() {
                    override fun onSatelliteStatusChanged(status: GnssStatus) {
                        val total = status.satelliteCount
                        var used = 0
                        for (i in 0 until total) {
                            if (status.usedInFix(i)) used++
                        }
                        val isEnabled = isGpsProviderEnabled()
                        val msg = when {
                            !isEnabled -> "⚠️ Localização desativada no tablet"
                            used >= 4 -> "🛰️ Fix GNSS Ativo: $used/$total satélites"
                            total > 0 -> "🛰️ $total satélites visíveis ($used no fix) - Aguardando travamento..."
                            else -> "⏳ Buscando satélites (necessário céu aberto)..."
                        }
                        _gpsStatus.value = GpsStatusInfo(
                            isGpsEnabled = isEnabled,
                            totalSatellites = total,
                            satellitesUsedInFix = used,
                            statusMessage = msg
                        )
                    }
                }
                gnssStatusCallback = callback
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    locationManager.registerGnssStatusCallback(context.mainExecutor, callback)
                } else {
                    @Suppress("DEPRECATION")
                    locationManager.registerGnssStatusCallback(callback, Handler(mainLooper))
                }
                Log.d("HWManager", "GnssStatusCallback registrado com sucesso")
            } catch (e: Exception) {
                Log.e("HWManager", "Erro ao registrar GnssStatusCallback", e)
            }
        }

        // SEMPRE registra GPS_PROVIDER mesmo que esteja desligado no instante do clique:
        // ao ligar a localização na barra do tablet, o provedor dispara onProviderEnabled automaticamente.
        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                0f,
                gpsLocationListener,
                mainLooper
            )
            isLocationRegistered = true
            Log.d("HWManager", "GPS_PROVIDER registrado com sucesso (enabled=$gpsEnabled)")
        } catch (e: Exception) {
            Log.e("HWManager", "Erro ao registrar GPS_PROVIDER", e)
        }

        // Fallback assistido secundário (API 31+ FUSED_PROVIDER) apenas para ambientes internos / cold-start
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.FUSED_PROVIDER,
                        1000L,
                        0f,
                        assistedLocationListener,
                        mainLooper
                    )
                    Log.d("HWManager", "FUSED_PROVIDER secundário registrado (fallback interno)")
                }
            } catch (e: Exception) {
                Log.w("HWManager", "FUSED_PROVIDER indisponível: ${e.message}")
            }
        }

        // Última localização conhecida fresca (< 60s)
        try {
            val lastGps = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val lastAssisted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                locationManager.getLastKnownLocation(LocationManager.FUSED_PROVIDER)
            } else null

            val candidate = lastGps ?: lastAssisted
            if (candidate != null) {
                val ageMs = System.currentTimeMillis() - candidate.time
                if (ageMs in 0..60_000L) {
                    if (lastGps != null) {
                        processDirectGpsLocation(lastGps)
                    } else {
                        assistedLocationListener.onLocationChanged(candidate)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("HWManager", "Erro ao obter última localização", e)
        }
    }

    private fun registerAccelerometer(periodMs: Long) {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: return
        if (isSensorRegistered) {
            sensorManager.unregisterListener(sensorListener)
        }
        val samplingPeriodUs = (periodMs.coerceIn(20L, 1000L) * 1000L).toInt()
        sensorManager.registerListener(sensorListener, accel, samplingPeriodUs)
        isSensorRegistered = true
        _currentSamplingPeriodMs.value = periodMs
    }

    fun updateSamplingPeriod(periodMs: Long) {
        val clamped = periodMs.coerceIn(20L, 1000L)
        if (clamped == _currentSamplingPeriodMs.value) return
        _currentSamplingPeriodMs.value = clamped
        if (isSensorRegistered) {
            registerAccelerometer(clamped)
            Log.d("HWManager", "Período de amostragem reconfigurado para ${clamped}ms (${1000.0 / clamped} Hz)")
        }
    }

    fun readBatteryTelemetry(): Pair<Float, Int> {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val tempC = (tempTenths / 10.0f).coerceIn(0f, 90f)
            val pct = if (scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 100
            Pair(tempC, pct)
        } catch (e: Exception) {
            Pair(30.0f, 100)
        }
    }

    private fun unregisterLocationListenersOnly() {
        if (isLocationRegistered) {
            runCatching { locationManager.removeUpdates(gpsLocationListener) }
            runCatching { locationManager.removeUpdates(assistedLocationListener) }
            isLocationRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && gnssStatusCallback != null) {
            runCatching { locationManager.unregisterGnssStatusCallback(gnssStatusCallback!!) }
            gnssStatusCallback = null
        }
    }

    fun stopAcquisition() {
        sensorManager.unregisterListener(sensorListener)
        isSensorRegistered = false
        unregisterLocationListenersOnly()
        if (isProvidersReceiverRegistered) {
            runCatching { context.unregisterReceiver(providersChangedReceiver) }
            isProvidersReceiverRegistered = false
        }
        lastGpsLocation = null
        lastDirectGpsRealtimeMs = 0L
    }
}
