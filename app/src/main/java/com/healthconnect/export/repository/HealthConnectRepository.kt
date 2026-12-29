package com.healthconnect.export.repository

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.VisibleForTesting
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.healthconnect.export.BuildConfig
import com.healthconnect.export.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

class HealthConnectRepository(
    private val context: Context,
) {
    companion object {
        private const val TAG = "HealthConnectRepo"
        private const val HEALTH_CONNECT_PACKAGE = "com.google.android.apps.healthdata"
        private const val PAGE_SIZE = 5000

        /**
         * Верхняя граница числа подробных измерений одного типа за сутки.
         *
         * Устройство, пишущее пульс раз в секунду, даёт 86 400 сэмплов в день — это
         * ~7 МБ JSON, и столько же пришлось бы заново отправлять на webhook каждые
         * два часа. Сверх лимита записи прореживаются равномерно (см. [capReadings]).
         */
        internal const val MAX_READINGS_PER_DAY = 2000

        /**
         * Пакеты приложений для фильтрации dataOrigin, упорядоченные по приоритету.
         * Берётся из KNOWN_SOURCE_PACKAGES в DataModels.kt.
         * Если данные есть от нескольких источников, берётся первый из списка.
         */
        val PREFERRED_PACKAGES: List<String> =
            com.healthconnect.export.data.KNOWN_SOURCE_PACKAGES.keys
                .toList()

        /**
         * Permission that allows reading Health Connect while the app is in the background.
         *
         * Android 14+ enforces it for every read that does not happen with a visible
         * activity; without it the scheduled workers fail with `SecurityException`.
         */
        val BACKGROUND_READ_PERMISSION: String = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    }

    private var client: HealthConnectClient? = null
        get() {
            if (field == null) {
                try {
                    val status = HealthConnectClient.getSdkStatus(context)
                    if (status == HealthConnectClient.SDK_AVAILABLE) {
                        field = HealthConnectClient.getOrCreate(context)
                    }
                } catch (_: Exception) {
                    field = null
                }
            }
            return field
        }

    suspend fun isHealthConnectAvailable(): Boolean = client != null

    /**
     * Проверяет, установлено ли приложение Health Connect на устройстве
     */
    fun isHealthConnectInstalled(): Boolean =
        try {
            context.packageManager.getPackageInfo(HEALTH_CONNECT_PACKAGE, 0)
            true
        } catch (_: Exception) {
            false
        }

    /**
     * Создаёт Intent для открытия экрана разрешений Health Connect
     * через ACTION_REQUEST_PERMISSIONS с разрешениями в extra
     */
    fun createHealthPermissionsIntent(permissions: Set<String>): Intent =
        Intent("androidx.health.ACTION_REQUEST_PERMISSIONS").apply {
            `package` = HEALTH_CONNECT_PACKAGE
            putStringArrayListExtra(
                "androidx.health.extra.PERMISSION_NAMES",
                ArrayList(permissions),
            )
        }

    /**
     * Возвращает ActivityResultContract для запроса разрешений Health Connect
     */
    fun createPermissionRequestContract(): ActivityResultContract<Set<String>, Set<String>> =
        PermissionController.createRequestPermissionResultContract()

    /**
     * Возвращает набор Health Connect разрешений для указанных типов данных
     */
    fun getPermissionsForTypes(
        types: Set<HealthDataType>,
        includeBackgroundRead: Boolean = false,
    ): Set<String> {
        val permissions = mutableSetOf<String>()
        types.forEach { type ->
            when (type) {
                HealthDataType.STEPS -> permissions.add(HealthPermission.getReadPermission(StepsRecord::class))
                HealthDataType.HEART_RATE -> permissions.add(HealthPermission.getReadPermission(HeartRateRecord::class))
                HealthDataType.HEART_RATE_VARIABILITY_RMSSD ->
                    permissions.add(HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class))
                HealthDataType.SLEEP -> permissions.add(HealthPermission.getReadPermission(SleepSessionRecord::class))
                HealthDataType.CALORIES -> permissions.add(HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class))
                HealthDataType.DISTANCE -> permissions.add(HealthPermission.getReadPermission(DistanceRecord::class))
                HealthDataType.FLOORS_CLIMBED -> permissions.add(HealthPermission.getReadPermission(FloorsClimbedRecord::class))
                HealthDataType.ACTIVE_CALORIES -> permissions.add(HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class))
                HealthDataType.WEIGHT -> permissions.add(HealthPermission.getReadPermission(WeightRecord::class))
                HealthDataType.BODY_FAT -> permissions.add(HealthPermission.getReadPermission(BodyFatRecord::class))
                HealthDataType.BLOOD_PRESSURE -> permissions.add(HealthPermission.getReadPermission(BloodPressureRecord::class))
                HealthDataType.BLOOD_GLUCOSE -> permissions.add(HealthPermission.getReadPermission(BloodGlucoseRecord::class))
                HealthDataType.OXYGEN_SATURATION -> permissions.add(HealthPermission.getReadPermission(OxygenSaturationRecord::class))
                HealthDataType.BODY_TEMPERATURE -> permissions.add(HealthPermission.getReadPermission(BodyTemperatureRecord::class))
                HealthDataType.RESPIRATORY_RATE -> permissions.add(HealthPermission.getReadPermission(RespiratoryRateRecord::class))
                HealthDataType.HYDRATION -> permissions.add(HealthPermission.getReadPermission(HydrationRecord::class))
                HealthDataType.RESTING_HEART_RATE -> permissions.add(HealthPermission.getReadPermission(RestingHeartRateRecord::class))
                HealthDataType.EXERCISE -> permissions.add(HealthPermission.getReadPermission(ExerciseSessionRecord::class))
                HealthDataType.NUTRITION -> permissions.add(HealthPermission.getReadPermission(NutritionRecord::class))
                HealthDataType.MENSTRUATION -> permissions.add(HealthPermission.getReadPermission(MenstruationFlowRecord::class))
                HealthDataType.SPEED -> permissions.add(HealthPermission.getReadPermission(SpeedRecord::class))
            }
        }
        if (includeBackgroundRead) permissions.add(BACKGROUND_READ_PERMISSION)
        return permissions
    }

    /**
     * Проверяет, какие разрешения уже предоставлены
     */
    suspend fun getGrantedPermissions(): Set<String> {
        val c = client ?: return emptySet()
        return c.permissionController.getGrantedPermissions()
    }

    /**
     * True when the app may currently read Health Connect from the background.
     *
     * On platforms that do not know the feature at all (Android 13 and lower, or a
     * provider without support) nothing is gated, so this returns true. On
     * Android 14+ it reflects the user-granted `READ_HEALTH_DATA_IN_BACKGROUND`
     * permission, which the scheduled workers need to read anything at all.
     */
    suspend fun backgroundReadDiagnostic(): String {
        val c = client ?: return "Health Connect client unavailable"
        val feature = runCatching {
            c.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        }.getOrNull()
        val granted = runCatching {
            c.permissionController.getGrantedPermissions().contains(BACKGROUND_READ_PERMISSION)
        }.getOrNull()
        return "SDK=${android.os.Build.VERSION.SDK_INT}, background feature=$feature, granted=$granted"
    }

    suspend fun hasBackgroundReadPermission(): Boolean {
        val c = client ?: return false
        val featureStatus =
            runCatching {
                c.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
            }.getOrNull()
        if (featureStatus != HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) return false
        return runCatching {
            c.permissionController.getGrantedPermissions().contains(BACKGROUND_READ_PERMISSION)
        }.getOrDefault(false)
    }

    /**
     * Проверяет, предоставлены ли все необходимые разрешения для указанных типов
     */
    suspend fun checkPermissions(types: Set<HealthDataType>): Boolean {
        val c = client ?: return false
        val required = getPermissionsForTypes(types)
        val granted = c.permissionController.getGrantedPermissions()
        return granted.containsAll(required)
    }

    /**
     * Discovers available data source packages by querying recent health records.
     * Returns a set of package names that have data available on device.
     */
    suspend fun getAvailableSources(): Set<String> =
        withContext(Dispatchers.IO) {
            val c = client ?: return@withContext emptySet()
            val now = Instant.now()
            val weekAgo = now.minus(7, ChronoUnit.DAYS)
            val timeFilter = TimeRangeFilter.between(weekAgo, now)

            val origins = mutableSetOf<String>()

            // Query steps as a representative data type to discover origins
            try {
                val stepsRequest =
                    ReadRecordsRequest(
                        StepsRecord::class,
                        timeRangeFilter = timeFilter,
                        pageSize = 1,
                    )
                val stepsResponse = c.readRecords(stepsRequest)
                stepsResponse.records.forEach { record ->
                    record.metadata.dataOrigin
                        ?.packageName
                        ?.let { origins.add(it) }
                }
            } catch (_: Exception) {
            }

            // Also query heart rate for more complete origin discovery
            try {
                val hrRequest =
                    ReadRecordsRequest(
                        HeartRateRecord::class,
                        timeRangeFilter = timeFilter,
                        pageSize = 1,
                    )
                val hrResponse = c.readRecords(hrRequest)
                hrResponse.records.forEach { record ->
                    record.metadata.dataOrigin
                        ?.packageName
                        ?.let { origins.add(it) }
                }
            } catch (_: Exception) {
            }

            Log.d(TAG, "getAvailableSources: $origins")
            origins
        }

    // ===== Pagination helper =====

    /**
     * Вычитывает ВСЕ записи для указанного типа, используя пагинацию.
     * Стандартный readRecords без pageToken возвращает до 10 000 записей,
     * а на некоторых прошивках (MIUI/HyperOS) может быть меньше (напр. 1000).
     * Чтобы гарантированно получить всё, используем pageToken из ответа.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal suspend fun <T : Record> readAllPages(
        request: ReadRecordsRequest<T>,
        onPageProgress: ((typeName: String, pageNumber: Int) -> Unit)? = null,
    ): List<T> {
        val c = client ?: return emptyList()
        val allRecords = mutableListOf<T>()
        val seenIds = mutableSetOf<String>()
        val seenPageTokens = mutableSetOf<String>()
        var pageToken: String? = null
        var pageCount = 0
        val maxPages = 100 // Safety limit to prevent infinite loops
        do {
            pageCount++
            if (pageCount > maxPages) {
                Log.w(TAG, "readAllPages: exceeded max pages ($maxPages), stopping")
                break
            }
            val recordType = request.recordType
            val typeName = recordType.simpleName ?: "Unknown"
            onPageProgress?.invoke(typeName, pageCount)
            val pageRequest =
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = request.timeRangeFilter,
                    dataOriginFilter = request.dataOriginFilter,
                    ascendingOrder = request.ascendingOrder,
                    pageSize = PAGE_SIZE,
                    pageToken = pageToken,
                )
            val response = c.readRecords(pageRequest)
            val recordsOnPage = response.records.size
            if (recordsOnPage == 0 && pageToken != null) {
                Log.w(TAG, "readAllPages: empty page with non-null pageToken, stopping")
                break
            }
            val newRecords =
                response.records.filter { record ->
                    val id = record.metadata.id
                    id.isBlank() || seenIds.add(id)
                }
            val duplicates = recordsOnPage - newRecords.size
            Log.d(
                TAG,
                "readAllPages($typeName): page=$pageCount, received=$recordsOnPage, " +
                    "uniqueOnPage=${newRecords.size}, duplicates=$duplicates, totalUnique=${allRecords.size + newRecords.size}",
            )
            if (recordsOnPage > 0 && newRecords.isEmpty()) {
                Log.w(TAG, "readAllPages($typeName): page contains only previously seen records; stopping")
                break
            }
            allRecords.addAll(newRecords)
            val nextToken = response.pageToken
            if (nextToken != null && (nextToken == pageToken || !seenPageTokens.add(nextToken))) {
                Log.w(TAG, "readAllPages($typeName): repeated pagination token; stopping")
                break
            }
            pageToken = nextToken
        } while (pageToken != null)
        return allRecords
    }

    // ===== Extraction functions (pure aggregation logic, no API calls) =====

    private fun extractSteps(
        records: List<StepsRecord>,
        selectedSourcePackage: String? = null,
    ): StepsData? {
        if (records.isEmpty()) return null
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val total = filtered.sumOf { it.count }
        Log.d(TAG, "extractSteps: records=${records.size}, filtered=${filtered.size}, totalSteps=$total")
        return StepsData(totalSteps = total, recordsCount = filtered.size)
    }

    // ===== Detailed readings =====
    //
    // The daily aggregates are what most consumers read, but a report for a doctor (or a
    // trend chart) needs every measurement, so each section also carries the raw readings
    // it was averaged from: local ISO-8601 time, the values, and the data-origin package.

    /** ISO-8601 local time with the record's own offset; device zone when the record has none. */
    internal fun localIso(
        instant: Instant,
        offset: ZoneOffset?,
    ): String =
        OffsetDateTime
            .ofInstant(instant, offset ?: ZoneId.systemDefault())
            .truncatedTo(ChronoUnit.MILLIS)
            .toString()

    internal fun sourceOf(record: Record): String = record.metadata.dataOrigin.packageName

    /**
     * Heart-rate samples as export readings, oldest first.
     *
     * Ordering must use each sample's [Instant], not its formatted string: records from
     * different apps carry different zone offsets, and sorting `2026-09-19T06:00-05:00`
     * against `2026-09-19T09:00+00:00` as text puts them in the wrong order.
     */
    internal fun heartRateReadings(records: List<HeartRateRecord>): List<HeartRateSample> =
        records
            .flatMap { record ->
                record.samples.map { sample ->
                    sample.time to HeartRateSample(localIso(sample.time, record.startZoneOffset), sample.beatsPerMinute, sourceOf(record))
                }
            }.sortedBy { it.first }
            .map { it.second }
            .capReadings()

    private fun extractHeartRate(records: List<HeartRateRecord>): HeartRateData? {
        if (records.isEmpty()) return null
        val samples = records.flatMap { it.samples }
        if (samples.isEmpty()) return null
        val beats = samples.map { it.beatsPerMinute }
        return HeartRateData(
            avgBpm = beats.average(),
            minBpm = beats.min().toInt(),
            maxBpm = beats.max().toInt(),
            recordsCount = records.size,
            samples = heartRateReadings(records),
        )
    }

    internal fun extractHrvRmssd(
        records: List<HeartRateVariabilityRmssdRecord>,
        selectedSourcePackage: String? = null,
    ): HrvRmssdData? {
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val values = filtered.map { it.heartRateVariabilityMillis }
        return HrvRmssdData(
            avgRmssdMs = values.average(),
            minRmssdMs = values.min(),
            maxRmssdMs = values.max(),
            recordsCount = filtered.size,
            readings = filtered
                .sortedBy { it.time }
                .map { HrvRmssdReading(localIso(it.time, it.zoneOffset), it.heartRateVariabilityMillis, sourceOf(it)) }
                .capReadings(),
        )
    }

    internal fun extractSleepForTest(records: List<SleepSessionRecord>): SleepData? {
        if (records.isEmpty()) return null
        val totalMinutes =
            records.sumOf {
                ChronoUnit.MINUTES.between(it.startTime, it.endTime)
            }
        val stageDurations = mutableMapOf<String, Long>()
        records.forEach { record ->
            record.stages.forEach { stage ->
                val name = sleepStageToString(stage.stage) ?: "Unknown"
                val duration = ChronoUnit.MINUTES.between(stage.startTime, stage.endTime)
                if (duration > 0) {
                    stageDurations[name] = (stageDurations[name] ?: 0) + duration
                }
            }
        }
        // A session includes awake intervals: the legacy field must remain
        // unchanged to preserve compatibility with existing archived JSON.
        // Count only recognised sleep stages; do not silently treat an unknown
        // or unclassified interval as sleep.
        val asleepMinutes = listOf("Light sleep", "Deep sleep", "REM sleep")
            .sumOf { stageDurations[it] ?: 0L }
        return SleepData(
            totalDurationMinutes = totalMinutes,
            sleepStages = stageDurations,
            sleepDurationMinutes = asleepMinutes.takeIf { it > 0L },
            recordsCount = records.size,
        )
    }

    private fun extractCalories(
        records: List<TotalCaloriesBurnedRecord>,
        selectedSourcePackage: String? = null,
    ): CaloriesData? {
        if (records.isEmpty()) return null
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val total = filtered.sumOf { it.energy.inKilocalories }
        val observation = EnergyIntervalDiagnostics.summarize(filtered.map { it.startTime to it.endTime })
        return CaloriesData(
            totalCalories = total,
            recordsCount = filtered.size,
            observedIntervalMinutes = observation?.observedIntervalMinutes,
            firstRecordStartUtc = observation?.firstRecordStartUtc,
            lastRecordEndUtc = observation?.lastRecordEndUtc,
        )
    }

    private fun extractDistance(
        records: List<DistanceRecord>,
        selectedSourcePackage: String? = null,
    ): DistanceData? {
        if (records.isEmpty()) return null
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val total = filtered.sumOf { it.distance.inMeters }
        return DistanceData(totalDistanceMeters = total, recordsCount = filtered.size)
    }

    private fun extractFloorsClimbed(
        records: List<FloorsClimbedRecord>,
        selectedSourcePackage: String? = null,
    ): FloorsClimbedData? {
        if (records.isEmpty()) return null
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val total = filtered.sumOf { it.floors }
        return FloorsClimbedData(totalFloors = total, recordsCount = filtered.size)
    }

    private fun extractActiveCalories(
        records: List<ActiveCaloriesBurnedRecord>,
        selectedSourcePackage: String? = null,
    ): ActiveCaloriesData? {
        if (records.isEmpty()) return null
        val filtered = filterByPreferredOrigin(records, selectedSourcePackage)
        if (filtered.isEmpty()) return null
        val total = filtered.sumOf { it.energy.inKilocalories }
        val observation = EnergyIntervalDiagnostics.summarize(filtered.map { it.startTime to it.endTime })
        return ActiveCaloriesData(
            totalCalories = total,
            recordsCount = filtered.size,
            observedIntervalMinutes = observation?.observedIntervalMinutes,
            firstRecordStartUtc = observation?.firstRecordStartUtc,
            lastRecordEndUtc = observation?.lastRecordEndUtc,
        )
    }

    private fun extractWeight(records: List<WeightRecord>): WeightData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.weight.inKilograms }.average()
        return WeightData(
            weightKg = avg,
            recordsCount = records.size,
            readings =
                records
                    .sortedBy { it.time }
                    .map { WeightReading(localIso(it.time, it.zoneOffset), it.weight.inKilograms, sourceOf(it)) }
                    .capReadings(),
        )
    }

    private fun extractBodyFat(records: List<BodyFatRecord>): BodyFatData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.percentage.value }.average()
        return BodyFatData(
            percentage = avg,
            recordsCount = records.size,
            readings =
                records
                    .sortedBy { it.time }
                    .map { BodyFatReading(localIso(it.time, it.zoneOffset), it.percentage.value, sourceOf(it)) }
                    .capReadings(),
        )
    }

    private fun extractBloodPressure(records: List<BloodPressureRecord>): BloodPressureData? {
        if (records.isEmpty()) return null
        val systolicAvg = records.map { it.systolic.inMillimetersOfMercury }.average()
        val diastolicAvg = records.map { it.diastolic.inMillimetersOfMercury }.average()
        val position = bodyPositionToString(records.firstOrNull()?.bodyPosition)
        return BloodPressureData(
            systolicMmHg = systolicAvg,
            diastolicMmHg = diastolicAvg,
            bodyPosition = position,
            recordsCount = records.size,
            readings =
                records
                    .sortedBy { it.time }
                    .map {
                        BloodPressureReading(
                            time = localIso(it.time, it.zoneOffset),
                            systolicMmHg = it.systolic.inMillimetersOfMercury,
                            diastolicMmHg = it.diastolic.inMillimetersOfMercury,
                            source = sourceOf(it),
                        )
                    }.capReadings(),
        )
    }

    private fun extractBloodGlucose(records: List<BloodGlucoseRecord>): BloodGlucoseData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.level.inMillimolesPerLiter }.average()
        val source = specimenSourceToString(records.firstOrNull()?.specimenSource)
        val mealType = mealTypeToString(records.firstOrNull()?.mealType)
        return BloodGlucoseData(
            level = avg,
            specimenSource = source,
            mealType = mealType,
            recordsCount = records.size,
            readings =
                records
                    .sortedBy { it.time }
                    .map {
                        BloodGlucoseReading(
                            time = localIso(it.time, it.zoneOffset),
                            levelMmolPerL = it.level.inMillimolesPerLiter,
                            levelMgPerDl = it.level.inMilligramsPerDeciliter,
                            source = sourceOf(it),
                        )
                    }.capReadings(),
        )
    }

    private fun extractOxygenSaturation(records: List<OxygenSaturationRecord>): OxygenSaturationData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.percentage.value }.average()
        return OxygenSaturationData(
            percentage = avg,
            recordsCount = records.size,
            readings =
                records
                    .sortedBy { it.time }
                    .map { OxygenSaturationReading(localIso(it.time, it.zoneOffset), it.percentage.value, sourceOf(it)) }
                    .capReadings(),
        )
    }

    private fun extractBodyTemperature(records: List<BodyTemperatureRecord>): BodyTemperatureData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.temperature.inCelsius }.average()
        val location = measurementLocationToString(records.firstOrNull()?.measurementLocation)
        return BodyTemperatureData(
            temperatureCelsius = avg,
            measurementLocation = location,
            recordsCount = records.size,
        )
    }

    private fun extractRespiratoryRate(records: List<RespiratoryRateRecord>): RespiratoryRateData? {
        if (records.isEmpty()) return null
        val avg = records.map { it.rate }.average()
        return RespiratoryRateData(rate = avg, recordsCount = records.size)
    }

    private fun extractHydration(records: List<HydrationRecord>): HydrationData? {
        if (records.isEmpty()) return null
        val total = records.sumOf { it.volume.inLiters }
        return HydrationData(totalVolumeLiters = total, recordsCount = records.size)
    }

    private fun extractRestingHeartRate(records: List<RestingHeartRateRecord>): RestingHeartRateData? {
        if (records.isEmpty()) return null
        val bpmValues = records.map { it.beatsPerMinute }
        return RestingHeartRateData(
            avgBpm = bpmValues.average(),
            minBpm = bpmValues.min(),
            maxBpm = bpmValues.max(),
            recordsCount = records.size,
        )
    }

    private fun extractExercises(records: List<ExerciseSessionRecord>): List<ExerciseData>? {
        if (records.isEmpty()) return null
        return records.map { record ->
            ExerciseData(
                exerciseType = exerciseTypeToString(record.exerciseType) ?: "Unknown",
                startTime = record.startTime.toDateTimeString(),
                endTime = record.endTime.toDateTimeString(),
                durationMinutes = ChronoUnit.MINUTES.between(record.startTime, record.endTime),
                title = record.title,
                notes = record.notes,
            )
        }
    }

    private fun extractNutrition(records: List<NutritionRecord>): List<NutritionData>? {
        if (records.isEmpty()) return null
        return records.map { record ->
            NutritionData(
                name = record.name,
                mealType = nutritionMealTypeToString(record.mealType),
                energyKcal = record.energy?.inKilocalories,
                proteinG = record.protein?.inGrams,
                totalCarbohydrateG = record.totalCarbohydrate?.inGrams,
                fatG = record.totalFat?.inGrams,
                dietaryFiberG = record.dietaryFiber?.inGrams,
                sugarG = record.sugar?.inGrams,
                saturatedFatG = record.saturatedFat?.inGrams,
                transFatG = record.transFat?.inGrams,
                cholesterolMg = record.cholesterol?.inMilligrams,
                sodiumMg = record.sodium?.inMilligrams,
                potassiumMg = record.potassium?.inMilligrams,
                caffeineMg = record.caffeine?.inMilligrams,
                calciumMg = record.calcium?.inMilligrams,
                ironMg = record.iron?.inMilligrams,
                magnesiumMg = record.magnesium?.inMilligrams,
                vitaminCMg = record.vitaminC?.inMilligrams,
                vitaminDMcg = record.vitaminD?.inMicrograms,
            )
        }
    }

    private fun extractSpeed(records: List<SpeedRecord>): SpeedData? {
        if (records.isEmpty()) return null
        val allSamples = records.flatMap { it.samples }
        if (allSamples.isEmpty()) return null
        val avgSpeed = allSamples.map { it.speed.inMetersPerSecond }.average()
        return SpeedData(
            avgSpeedMetersPerSecond = avgSpeed,
            recordsCount = records.size,
        )
    }

    private fun extractMenstruation(records: List<MenstruationFlowRecord>): MenstruationData? {
        if (records.isEmpty()) return null
        val record = records.first()
        return MenstruationData(
            flowType = menstruationFlowToString(record.flow),
            time = record.time.toDateTimeString(),
        )
    }

    // ===== Batch period reader =====

    // ── Type handler for data-type-agnostic batch processing ──

    /**
     * Reads health data for an entire period in batch mode.
     * For each data type, makes ONE API call to read ALL records for the full period,
     * then groups results by day. This avoids rate limiting from N×M calls (N=days, M=types).
     */
    private class TypeHandler(
        val recordClass: KClass<out Record>,
        val timeSelector: (Any) -> Instant,
        val extract: (List<*>, String?) -> Any?,
        val updateRecord: (DailyHealthRecord, Any?) -> DailyHealthRecord,
    )

    private val typeHandlers: Map<HealthDataType, TypeHandler> =
        mapOf(
            HealthDataType.STEPS to
                TypeHandler(
                    StepsRecord::class,
                    { (it as StepsRecord).startTime },
                    { r, p -> extractSteps(r as List<StepsRecord>, p) },
                    { r, d -> r.copy(steps = d as StepsData?) },
                ),
            HealthDataType.HEART_RATE to
                TypeHandler(
                    HeartRateRecord::class,
                    { (it as HeartRateRecord).startTime },
                    { r, _ -> extractHeartRate(r as List<HeartRateRecord>) },
                    { r, d -> r.copy(heartRate = d as HeartRateData?) },
                ),
            HealthDataType.HEART_RATE_VARIABILITY_RMSSD to
                TypeHandler(
                    HeartRateVariabilityRmssdRecord::class,
                    { (it as HeartRateVariabilityRmssdRecord).time },
                    { r, p -> extractHrvRmssd(r as List<HeartRateVariabilityRmssdRecord>, p) },
                    { r, d -> r.copy(hrvRmssd = d as HrvRmssdData?) },
                ),
            HealthDataType.SLEEP to
                TypeHandler(
                    SleepSessionRecord::class,
                    { (it as SleepSessionRecord).startTime },
                    { r, _ -> extractSleepForTest(r as List<SleepSessionRecord>) },
                    { r, d -> r.copy(sleep = d as SleepData?) },
                ),
            HealthDataType.CALORIES to
                TypeHandler(
                    TotalCaloriesBurnedRecord::class,
                    { (it as TotalCaloriesBurnedRecord).startTime },
                    { r, p -> extractCalories(r as List<TotalCaloriesBurnedRecord>, p) },
                    { r, d -> r.copy(calories = d as CaloriesData?) },
                ),
            HealthDataType.DISTANCE to
                TypeHandler(
                    DistanceRecord::class,
                    { (it as DistanceRecord).startTime },
                    { r, p -> extractDistance(r as List<DistanceRecord>, p) },
                    { r, d -> r.copy(distance = d as DistanceData?) },
                ),
            HealthDataType.FLOORS_CLIMBED to
                TypeHandler(
                    FloorsClimbedRecord::class,
                    { (it as FloorsClimbedRecord).startTime },
                    { r, p -> extractFloorsClimbed(r as List<FloorsClimbedRecord>, p) },
                    { r, d -> r.copy(floorsClimbed = d as FloorsClimbedData?) },
                ),
            HealthDataType.ACTIVE_CALORIES to
                TypeHandler(
                    ActiveCaloriesBurnedRecord::class,
                    { (it as ActiveCaloriesBurnedRecord).startTime },
                    { r, p -> extractActiveCalories(r as List<ActiveCaloriesBurnedRecord>, p) },
                    { r, d -> r.copy(activeCalories = d as ActiveCaloriesData?) },
                ),
            HealthDataType.WEIGHT to
                TypeHandler(
                    WeightRecord::class,
                    { (it as WeightRecord).time },
                    { r, _ -> extractWeight(r as List<WeightRecord>) },
                    { r, d -> r.copy(weight = d as WeightData?) },
                ),
            HealthDataType.BODY_FAT to
                TypeHandler(
                    BodyFatRecord::class,
                    { (it as BodyFatRecord).time },
                    { r, _ -> extractBodyFat(r as List<BodyFatRecord>) },
                    { r, d -> r.copy(bodyFat = d as BodyFatData?) },
                ),
            HealthDataType.BLOOD_PRESSURE to
                TypeHandler(
                    BloodPressureRecord::class,
                    { (it as BloodPressureRecord).time },
                    { r, _ -> extractBloodPressure(r as List<BloodPressureRecord>) },
                    { r, d -> r.copy(bloodPressure = d as BloodPressureData?) },
                ),
            HealthDataType.BLOOD_GLUCOSE to
                TypeHandler(
                    BloodGlucoseRecord::class,
                    { (it as BloodGlucoseRecord).time },
                    { r, _ -> extractBloodGlucose(r as List<BloodGlucoseRecord>) },
                    { r, d -> r.copy(bloodGlucose = d as BloodGlucoseData?) },
                ),
            HealthDataType.OXYGEN_SATURATION to
                TypeHandler(
                    OxygenSaturationRecord::class,
                    { (it as OxygenSaturationRecord).time },
                    { r, _ -> extractOxygenSaturation(r as List<OxygenSaturationRecord>) },
                    { r, d -> r.copy(oxygenSaturation = d as OxygenSaturationData?) },
                ),
            HealthDataType.BODY_TEMPERATURE to
                TypeHandler(
                    BodyTemperatureRecord::class,
                    { (it as BodyTemperatureRecord).time },
                    { r, _ -> extractBodyTemperature(r as List<BodyTemperatureRecord>) },
                    { r, d -> r.copy(bodyTemperature = d as BodyTemperatureData?) },
                ),
            HealthDataType.RESPIRATORY_RATE to
                TypeHandler(
                    RespiratoryRateRecord::class,
                    { (it as RespiratoryRateRecord).time },
                    { r, _ -> extractRespiratoryRate(r as List<RespiratoryRateRecord>) },
                    { r, d -> r.copy(respiratoryRate = d as RespiratoryRateData?) },
                ),
            HealthDataType.HYDRATION to
                TypeHandler(
                    HydrationRecord::class,
                    { (it as HydrationRecord).startTime },
                    { r, _ -> extractHydration(r as List<HydrationRecord>) },
                    { r, d -> r.copy(hydration = d as HydrationData?) },
                ),
            HealthDataType.RESTING_HEART_RATE to
                TypeHandler(
                    RestingHeartRateRecord::class,
                    { (it as RestingHeartRateRecord).time },
                    { r, _ -> extractRestingHeartRate(r as List<RestingHeartRateRecord>) },
                    { r, d -> r.copy(restingHeartRate = d as RestingHeartRateData?) },
                ),
            HealthDataType.EXERCISE to
                TypeHandler(
                    ExerciseSessionRecord::class,
                    { (it as ExerciseSessionRecord).startTime },
                    { r, _ -> extractExercises(r as List<ExerciseSessionRecord>) },
                    { r, d -> r.copy(exercises = d as List<ExerciseData>?) },
                ),
            HealthDataType.NUTRITION to
                TypeHandler(
                    NutritionRecord::class,
                    { (it as NutritionRecord).startTime },
                    { r, _ -> extractNutrition(r as List<NutritionRecord>) },
                    { r, d -> r.copy(nutrition = d as List<NutritionData>?) },
                ),
            HealthDataType.SPEED to
                TypeHandler(
                    SpeedRecord::class,
                    { (it as SpeedRecord).startTime },
                    { r, _ -> extractSpeed(r as List<SpeedRecord>) },
                    { r, d -> r.copy(speed = d as SpeedData?) },
                ),
            HealthDataType.MENSTRUATION to
                TypeHandler(
                    MenstruationFlowRecord::class,
                    { (it as MenstruationFlowRecord).time },
                    { r, _ -> extractMenstruation(r as List<MenstruationFlowRecord>) },
                    { r, d -> r.copy(menstruation = d as MenstruationData?) },
                ),
        )

    /**
     * Processes a single health data type: reads all pages, groups by day,
     * extracts aggregated data, and updates the daysMap.
     */
    private suspend fun processTypeData(
        handler: TypeHandler,
        type: HealthDataType,
        daysMap: MutableMap<String, DailyHealthRecord>,
        timeFilter: TimeRangeFilter,
        startDate: LocalDate,
        endDate: LocalDate,
        selectedSourcePackage: String?,
        onPageProgress: ((typeName: String, pageNumber: Int) -> Unit)?,
    ) {
        val typeName = type.displayName
        // When a specific source is selected, push the filter down to the API so we don't
        // read (and then discard) records from every other source. In auto mode we still
        // read all sources and let filterByPreferredOrigin pick the best one.
        val originFilter: Set<DataOrigin>? =
            selectedSourcePackage
                ?.takeIf { it.isNotBlank() }
                ?.let { setOf(DataOrigin(it)) }
        val allRecords =
            if (originFilter != null) {
                readAllPages(
                    ReadRecordsRequest(handler.recordClass, timeRangeFilter = timeFilter, dataOriginFilter = originFilter),
                ) { _, page -> onPageProgress?.invoke(typeName, page) }
            } else {
                readAllPages(
                    ReadRecordsRequest(handler.recordClass, timeRangeFilter = timeFilter),
                ) { _, page -> onPageProgress?.invoke(typeName, page) }
            }

        val byDay = allRecords.groupBy { record -> clampToWindow(handler.timeSelector(record), startDate, endDate).toString() }
        byDay.forEach { (dateStr, records) ->
            // Only reachable if the caller seeded daysMap with a different window.
            val existing = daysMap[dateStr] ?: return@forEach
            val contributingRecords =
                when (type) {
                    HealthDataType.STEPS,
                    HealthDataType.HEART_RATE_VARIABILITY_RMSSD,
                    HealthDataType.CALORIES,
                    HealthDataType.DISTANCE,
                    HealthDataType.FLOORS_CLIMBED,
                    HealthDataType.ACTIVE_CALORIES,
                    -> filterByPreferredOrigin(records, selectedSourcePackage)
                    HealthDataType.HEART_RATE -> records.filter { (it as HeartRateRecord).samples.isNotEmpty() }
                    HealthDataType.SPEED -> records.filter { (it as SpeedRecord).samples.isNotEmpty() }
                    HealthDataType.MENSTRUATION -> records.take(1)
                    else -> records
                }
            val extracted = handler.extract(records, selectedSourcePackage)
            val updated = handler.updateRecord(existing, extracted)
            val provenance = existing.provenance
            daysMap[dateStr] =
                if (extracted != null && provenance != null) {
                    val key = if (type == HealthDataType.EXERCISE) "exercises" else type.name.lowercase(java.util.Locale.ROOT)
                    val sources = contributingRecords.map { sourceOf(it) }.distinct().sorted()
                    updated.copy(provenance = provenance.copy(sourcesByType = provenance.sourcesByType + (key to sources)))
                } else {
                    updated
                }
        }

        Log.d(TAG, "readPeriodInBatch ${type.name}: total=${allRecords.size}, days=${byDay.size}")
    }

    /**
     * Maps an instant onto the day it is attributed to inside the export window.
     *
     * Health Connect returns every interval record that merely *overlaps* the
     * requested range, not only those starting inside it: a sleep session running
     * 23:00 -> 07:00 comes back for a window that begins at 00:00 of the next day,
     * even though its start day lies outside the window. The caller pre-seeds its
     * day map with exactly the requested days, so attributing such a record to its
     * own start day would abort the whole export.
     *
     * Clamping to the nearest window boundary keeps the data and the export alive.
     * This is the common case rather than an edge case for the background workers,
     * which read a single day at a time.
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal fun clampToWindow(
        instant: Instant,
        startDate: LocalDate,
        endDate: LocalDate,
    ): LocalDate {
        val day = instant.atZone(ZoneId.systemDefault()).toLocalDate()
        return when {
            day.isBefore(startDate) -> startDate
            day.isAfter(endDate) -> endDate
            else -> day
        }
    }

    suspend fun readPeriodInBatch(
        startDate: LocalDate,
        endDate: LocalDate,
        types: Set<HealthDataType>,
        selectedSourcePackage: String? = null,
        onPageProgress: ((typeName: String, pageNumber: Int) -> Unit)? = null,
    ): List<DailyHealthRecord> =
        withContext(Dispatchers.IO) {
            val start = startDate.atStartOfDay(ZoneId.systemDefault()).toInstant()
            val end = endDate.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant()
            val timeFilter = TimeRangeFilter.between(start, end)

            Log.d(TAG, "readPeriodInBatch: start=$startDate, end=$endDate, types=$types, source=$selectedSourcePackage")
            Log.d(TAG, "readPeriodInBatch: timeFilter start=$start, end=$end")

            val metadata =
                ExportMetadata(
                    appVersion = BuildConfig.VERSION_NAME,
                    exportTimestamp = Instant.now().toDateTimeString(),
                    timezone = ZoneId.systemDefault().id,
                    sourceDevice = android.os.Build.MODEL,
                )

            // Build a map: date -> record, pre-populated for every day in range
            val daysMap = mutableMapOf<String, DailyHealthRecord>()
            var current = startDate
            while (!current.isAfter(endDate)) {
                daysMap[current.toString()] =
                    DailyHealthRecord(
                        date = current.toString(),
                        metadata = metadata,
                        provenance = com.healthconnect.export.data.ExportProvenance(
                            selectionMode = if (selectedSourcePackage.isNullOrBlank()) "auto" else "explicit",
                            selectedSource = selectedSourcePackage?.takeIf { it.isNotBlank() },
                        ),
                    )
                current = current.plusDays(1)
            }

            // Process each requested data type through its registered handler
            types.forEach { type ->
                val handler = typeHandlers[type]
                if (handler != null) {
                    processTypeData(handler, type, daysMap, timeFilter, startDate, endDate, selectedSourcePackage, onPageProgress)
                } else {
                    Log.w(TAG, "readPeriodInBatch: no handler registered for $type")
                }
            }

            // Build sorted result list (compatible with minSdk 28)
            val result = mutableListOf<DailyHealthRecord>()
            var day = startDate
            while (!day.isAfter(endDate)) {
                result.add(daysMap[day.toString()] ?: DailyHealthRecord(date = day.toString(), metadata = metadata))
                day = day.plusDays(1)
            }

            val daysWithData = result.count { it.hasAnyData() }
            Log.d(TAG, "readPeriodInBatch: completed, ${result.size} days total, $daysWithData days with data")
            result
        }

    // ===== Private readers (now delegate to extraction functions) =====

    /**
     * Фильтрует записи по предпочитаемому пакету-источнику данных.
     * Необходимо, чтобы одни и те же данные не суммировались от разных источников одновременно.
     *
     * @param selectedSourcePackage если задан — используется только этот источник
     * @param records записи для фильтрации
     * @return отфильтрованные записи от одного источника
     */
    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal fun <T> filterByPreferredOrigin(
        records: List<T>,
        selectedSourcePackage: String? = null,
    ): List<T> {
        if (records.isEmpty()) return records

        val groupedByOrigin =
            records.groupBy { record ->
                val origin = (record as? androidx.health.connect.client.records.Record)?.metadata?.dataOrigin
                origin?.packageName ?: "unknown"
            }

        Log.d(TAG, "filterByPreferredOrigin: sources=${groupedByOrigin.keys}, selected=$selectedSourcePackage")

        // 0. If user explicitly selected a source, use it (even if not in preferred list)
        if (selectedSourcePackage != null) {
            val selected = groupedByOrigin[selectedSourcePackage]
            if (selected != null) {
                Log.d(TAG, "filterByPreferredOrigin: using user-selected '$selectedSourcePackage' (${selected.size} records)")
                return selected
            }
            // Fail closed: an explicit Zepp selection must never silently emit Fit/Samsung records.
            Log.w(TAG, "filterByPreferredOrigin: selected '$selectedSourcePackage' has no records; returning empty list")
            return emptyList()
        }

        // 1. Try preferred packages in order
        for (preferred in PREFERRED_PACKAGES) {
            if (groupedByOrigin.containsKey(preferred)) {
                val selected = groupedByOrigin[preferred]!!
                Log.d(
                    TAG,
                    "filterByPreferredOrigin: using '$preferred' (${selected.size} records), ignoring ${groupedByOrigin.keys - preferred}",
                )
                return selected
            }
        }

        // 2. Fallback: pick the source with the most records (never mix sources)
        val bestSource = groupedByOrigin.maxByOrNull { (_, records) -> records.size }
        if (bestSource != null) {
            val (source, selected) = bestSource
            Log.d(
                TAG,
                "filterByPreferredOrigin: no preferred, using '$source' with most records (${selected.size}), ignoring ${groupedByOrigin.keys - source}",
            )
            return selected
        }

        return records
    }
}

/**
 * Evenly subsamples [this] down to [max] entries, keeping the first and the last.
 *
 * The cap bounds the payload: a device that writes heart rate every second produces
 * 86 400 samples a day, and that day file is re-sent to the webhook every two hours.
 * The stride keeps the curve representative instead of truncating it after midday.
 */
internal fun <T> List<T>.capReadings(max: Int = HealthConnectRepository.MAX_READINGS_PER_DAY): List<T> {
    if (size <= max || max < 2) return this
    val step = (size - 1).toDouble() / (max - 1)
    return List(max) { index -> this[(index * step).toInt().coerceAtMost(size - 1)] }
}
