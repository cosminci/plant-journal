package gardening.usecases

import gardening.usecases.PlantAttentionMonitor.StartAttentionResult

import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantAttentionStore.{ListAttentionPlantsResult, ReadWateringsResult}
import gardening.usecases.PlantAttentionMonitor.RefreshAttentionResult
import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.plants.*
import gardening.ports.{DormancyStore, PlantAttentionStore, PlantAttentionMonitorMetricsApi}
import gardening.capabilities.TestImplicits
import io.github.iltotore.iron.autoRefine

import language.experimental.captureChecking

import java.time.{Instant, LocalDate}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.duration.*
import scala.jdk.DurationConverters.*

class PlantAttentionMonitorComponentTest extends munit.FunSuite with TestImplicits:

  private given metrics: PlantAttentionMonitorMetricsApi = new PlantAttentionMonitorMetricsApi:
    def setWateringUrgencyRatio(plant: PlantId, ratio: Double): Unit      = ()
    def setWateringCadence(plant: PlantId, cadence: FiniteDuration): Unit = ()

  private val referenceTime = Instant.parse("2026-01-01T00:00:00Z")
  private val componentId   = SubstrateComponentId(buildUuid(1))
  private val substrate     = Substrate.of(List(SubstratePart(componentId, 100))).toOption.getOrElse(fail("invalid substrate"))
  private val plant         =
    Plant(PlantId(buildUuid(1).toString), PlantDetails(Species("Ficus"), none, Location("Office"), substrate, PlantStatus.Active), Instant.EPOCH)
  private val unbounded = WateringWindow(maybeFromInclusive = None, maybeUntilExclusive = None)

  test(s"should return ${WateringAttention.Unavailable} when a plant has fewer than five recorded waterings"):
    val measurementTime      = referenceTime
    val wateringInterval     = 1.day
    val elapsedSinceWatering = 12.hours
    val latestWatering       = measurementTime - elapsedSinceWatering
    val wateringDates        = Vector.tabulate(4)(index => latestWatering - wateringInterval * index.toLong)
    val wateringHistory      = wateringDates
    val samplesRead          = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults        = Vector(samplesRead)

    val refs    = Refs()
    val monitor =
      buildMonitor(refs, now = () => measurementTime, getAttentionSamplesResults = sampleResults)
    val expectedWatering   = WateringAttention.Unavailable(sampleCount = 4, maybeElapsed = elapsedSinceWatering.some)
    val expectedProjection = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)
    assertEquals(refs.getAttentionSamplesRequests.get(), Vector(20))

  test("should classify watering attention by elapsed time across the Current/Overdue/RedAlert boundaries"):
    val averageInterval = 1.day
    val firstOverdue    = averageInterval + 1.milli
    val lastOverdue     = averageInterval + 24.hours - 1.milli
    val firstRedAlert   = averageInterval + 24.hours
    val afterRedAlert   = firstRedAlert + 1.milli
    val cases           = Vector(
      averageInterval -> WateringAttention.Current(sampleCount = 5, averageInterval = averageInterval, elapsed = averageInterval),
      firstOverdue    -> WateringAttention.Overdue(sampleCount = 5, averageInterval = averageInterval, elapsed = firstOverdue),
      lastOverdue     -> WateringAttention.Overdue(sampleCount = 5, averageInterval = averageInterval, elapsed = lastOverdue),
      firstRedAlert   -> WateringAttention.RedAlert(sampleCount = 5, averageInterval = averageInterval, elapsed = firstRedAlert),
      afterRedAlert   -> WateringAttention.RedAlert(sampleCount = 5, averageInterval = averageInterval, elapsed = afterRedAlert)
    )

    val actual = cases.map: (elapsedSinceWatering, _) =>
      val latestWatering  = referenceTime - elapsedSinceWatering
      val wateringDates   = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
      val wateringHistory = wateringDates
      val sampleResults   = Vector(GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory))))

      buildMonitor(now = () => referenceTime, getAttentionSamplesResults = sampleResults).current

    val expected =
      cases.map((_, expectedWatering) => AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, expectedWatering))))

    assertEquals(actual, expected)

  test("should publish an empty projection when there are no active plants"):
    val monitor            = buildMonitor()
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector.empty)

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Unavailable} when a plant has no watering samples"):
    val wateringHistory = Vector.empty
    val samplesRead     = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults   = Vector(samplesRead)

    val monitor            = buildMonitor(getAttentionSamplesResults = sampleResults)
    val expectedWatering   = WateringAttention.Unavailable(sampleCount = 0, maybeElapsed = none)
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Current} when watering timestamps and elapsed time are equal"):
    val wateringDates   = Vector.fill(5)(referenceTime)
    val wateringHistory = wateringDates
    val samplesRead     = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults   = Vector(samplesRead)

    val monitor            = buildMonitor(getAttentionSamplesResults = sampleResults)
    val expectedWatering   = WateringAttention.Current(sampleCount = 5, averageInterval = 0.millis, elapsed = 0.millis)
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Overdue} when equal watering timestamps have positive elapsed time"):
    val measurementTime = referenceTime + 1.milli
    val wateringDates   = Vector.fill(5)(referenceTime)
    val wateringHistory = wateringDates
    val samplesRead     = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults   = Vector(samplesRead)

    val monitor            = buildMonitor(now = () => measurementTime, getAttentionSamplesResults = sampleResults)
    val expectedWatering   = WateringAttention.Overdue(sampleCount = 5, averageInterval = 0.millis, elapsed = 1.milli)
    val expectedProjection = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Current} immediately after construction before any refresh"):
    val initialMeasurementTime = referenceTime
    val averageInterval        = 1.day
    val initialElapsed         = 12.hours
    val latestWatering         = initialMeasurementTime - initialElapsed
    val wateringDates          = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val wateringHistory        = wateringDates
    val samplesRead            = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults          = Vector(samplesRead)

    val currentTime        = AtomicReference(initialMeasurementTime)
    val monitor            = buildMonitor(now = () => currentTime.get(), getAttentionSamplesResults = sampleResults)
    val initialWatering    = WateringAttention.Current(sampleCount = 5, averageInterval = averageInterval, elapsed = initialElapsed)
    val expectedProjection = AttentionProjection(measuredAt = initialMeasurementTime, plants = Vector(PlantAttention(plant.id, initialWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Overdue} then ${WateringAttention.RedAlert} as refreshes advance without new waterings"):
    val initialMeasurementTime = referenceTime
    val averageInterval        = 1.day
    val initialElapsed         = 12.hours
    val latestWatering         = initialMeasurementTime - initialElapsed
    val wateringDates          = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val wateringHistory        = wateringDates
    val samplesRead            = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val sampleResults          = Vector(samplesRead)

    val currentTime              = AtomicReference(initialMeasurementTime)
    val monitor                  = buildMonitor(now = () => currentTime.get(), getAttentionSamplesResults = sampleResults)
    val refreshedMeasurementTime = initialMeasurementTime + 1.day
    currentTime.set(refreshedMeasurementTime)
    val refreshResult = monitor.refreshAll()

    val refreshedElapsed    = initialElapsed + 1.day
    val refreshedWatering   = WateringAttention.Overdue(sampleCount = 5, averageInterval = averageInterval, elapsed = refreshedElapsed)
    val refreshedProjection = AttentionProjection(measuredAt = refreshedMeasurementTime, plants = Vector(PlantAttention(plant.id, refreshedWatering)))
    val expectedRefresh     = RefreshAttentionResult.Refreshed(refreshedProjection)

    assertEquals(refreshResult, expectedRefresh)

    val laterMeasurementTime = refreshedMeasurementTime + 1.day
    currentTime.set(laterMeasurementTime)
    val laterRefreshResult = monitor.refreshAll()

    val laterElapsed    = refreshedElapsed + 1.day
    val laterWatering   = WateringAttention.RedAlert(sampleCount = 5, averageInterval = averageInterval, elapsed = laterElapsed)
    val laterProjection = AttentionProjection(measuredAt = laterMeasurementTime, plants = Vector(PlantAttention(plant.id, laterWatering)))

    assertEquals(laterRefreshResult, RefreshAttentionResult.Refreshed(laterProjection))

  test(s"should infer ${WateringAttention.Current} from a fifth recorded watering when refreshed"):
    val measurementTime       = referenceTime
    val averageInterval       = 1.day
    val elapsedSinceWatering  = 12.hours
    val latestWatering        = measurementTime - elapsedSinceWatering
    val beforeWateringDates   = Vector.tabulate(4)(index => latestWatering - averageInterval * index.toLong)
    val beforeWateringHistory = beforeWateringDates
    val beforeWatering        = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, beforeWateringHistory)))
    val afterWateringDates    = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val afterWateringHistory  = afterWateringDates
    val afterWatering         = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, afterWateringHistory)))
    val sampleResults         = Vector(beforeWatering, afterWatering)

    val monitor               = buildMonitor(now = () => measurementTime, getAttentionSamplesResults = sampleResults)
    val expectedWatering      = WateringAttention.Current(sampleCount = 5, averageInterval = averageInterval, elapsed = elapsedSinceWatering)
    val refreshedProjection   = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))
    val expectedRefreshResult = RefreshAttentionResult.Refreshed(refreshedProjection)

    assertEquals(monitor.refreshAll(), expectedRefreshResult)

  test(s"should return ${WateringAttention.Unavailable} after a recorded watering is removed and attention is refreshed"):
    val measurementTime      = referenceTime
    val averageInterval      = 1.day
    val elapsedSinceWatering = 12.hours
    val latestWatering       = measurementTime - elapsedSinceWatering
    val beforeRemovalDates   = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val beforeRemovalHistory = beforeRemovalDates
    val beforeRemoval        = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, beforeRemovalHistory)))
    val afterRemovalDates    = Vector.tabulate(4)(index => latestWatering - averageInterval * index.toLong)
    val afterRemovalHistory  = afterRemovalDates
    val afterRemoval         = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, afterRemovalHistory)))
    val sampleResults        = Vector(beforeRemoval, afterRemoval)

    val monitor               = buildMonitor(now = () => measurementTime, getAttentionSamplesResults = sampleResults)
    val expectedWatering      = WateringAttention.Unavailable(sampleCount = 4, maybeElapsed = elapsedSinceWatering.some)
    val refreshedProjection   = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))
    val expectedRefreshResult = RefreshAttentionResult.Refreshed(refreshedProjection)

    assertEquals(monitor.refreshAll(), expectedRefreshResult)

  test("should retain the last complete projection when refresh fails"):
    val measurementTime      = referenceTime
    val averageInterval      = 1.day
    val elapsedSinceWatering = 12.hours
    val latestWatering       = measurementTime - elapsedSinceWatering
    val wateringDates        = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val wateringHistory      = wateringDates
    val samplesRead          = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, wateringHistory)))
    val failure              = RuntimeException("store down")
    val samplesReadFailed    = GetAttentionSamplesResult.ReadFailed(failure)
    val sampleResults        = Vector(samplesRead, samplesReadFailed)

    val monitor           = buildMonitor(now = () => measurementTime, getAttentionSamplesResults = sampleResults)
    val initialProjection = monitor.current

    val expectedRefreshResult = RefreshAttentionResult.RefreshFailed(failure)

    assertEquals(monitor.refreshAll(), expectedRefreshResult)
    assertEquals(monitor.current, initialProjection)

  test("should exclude an archived plant after refreshing attention from active samples"):
    val wateringHistory = Vector.empty
    val remainingPlant  = plant.copy(id = PlantId(buildUuid(2).toString))
    val initialSamples  = GetAttentionSamplesResult.Read(
      Vector(PlantAttentionSample(plant.id, wateringHistory), PlantAttentionSample(remainingPlant.id, wateringHistory))
    )
    val refreshedSamples  = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(remainingPlant.id, wateringHistory)))
    val monitor           = buildMonitor(getAttentionSamplesResults = Vector(initialSamples, refreshedSamples))
    val initialProjection = monitor.current
    val refreshed         = monitor.refreshAll()
    val currentProjection = monitor.current

    val remainingAttention = PlantAttention(
      remainingPlant.id,
      WateringAttention.Unavailable(sampleCount = 0, maybeElapsed = none)
    )
    val expectedProjection = AttentionProjection(referenceTime, Vector(remainingAttention))

    assertEquals(initialProjection.plants.map(_.plantId), Vector(plant.id, remainingPlant.id))
    assertEquals(refreshed, RefreshAttentionResult.Refreshed(expectedProjection))
    assertEquals(currentProjection, expectedProjection)

  test("should exclude the waterings in a closed dormancy period"):
    val end     = referenceTime.minusSeconds(86400)
    val start   = end.minusSeconds(86400)
    val id      = DormancyPeriodId(buildUuid(1).toString)
    val closed  = DormancyPeriod(id, LocalDate.of(2025, 12, 30), LocalDate.of(2025, 12, 31).some)
    val samples = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, Vector.empty)))
    val windows = Map(
      unbounded.copy(maybeFromInclusive = end.some)    -> ReadWateringsResult.Read(Vector(end)),
      unbounded.copy(maybeUntilExclusive = start.some) -> ReadWateringsResult.Read(Vector(start.minusSeconds(1)))
    )
    val refs  = Refs()
    val awake = buildMonitor(refs, getAttentionSamplesResults = Vector(samples), periods = Map(plant.id -> Vector(closed)), windowResults = windows)

    assertEquals(awake.current.plants.map(_.watering), Vector(WateringAttention.Unavailable(2, 86400.seconds.some)))
    assertEquals(refs.getAttentionSamplesRequests.get(), Vector(20, 19))

  test("should omit a plant while its dormancy period is open"):
    val open    = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), LocalDate.of(2025, 12, 30), maybeEndedAt = None)
    val samples = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, Vector.empty)))
    val refs    = Refs()

    val monitor = buildMonitor(refs, getAttentionSamplesResults = Vector(samples), periods = Map(plant.id -> Vector(open)))

    assertEquals(monitor.current.plants, Vector.empty)
    assertEquals(refs.getAttentionSamplesRequests.get(), Vector.empty)

  test("should fail construction when the initial projection cannot be materialized"):
    val failure           = RuntimeException("store down")
    val samplesReadFailed = GetAttentionSamplesResult.ReadFailed(failure)

    val result =
      startMonitor(Refs(), () => referenceTime, Vector(samplesReadFailed), _ => ListDormancyPeriodsResult.Read(Vector.empty), Map.empty)

    assertEquals(result, StartAttentionResult.StartFailed(failure))

  test("should preserve the last projection if an eligible watering window cannot be read"):
    val failure  = RuntimeException("watering read failed")
    val readings = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, Vector.empty)))
    val monitor  = buildMonitor(
      getAttentionSamplesResults = Vector(GetAttentionSamplesResult.Read(Vector.empty), readings),
      windowResults = Map(unbounded -> ReadWateringsResult.ReadFailed(failure))
    )
    val previous = monitor.current
    assertEquals(monitor.refreshAll(), RefreshAttentionResult.RefreshFailed(failure))
    assertEquals(monitor.current, previous)

  test("should preserve the projection if dormancy periods cannot be read"):
    val failure  = RuntimeException("dormancy read failed")
    val readings = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, Vector.empty)))
    val monitor  = buildMonitor(
      getAttentionSamplesResults = Vector(GetAttentionSamplesResult.Read(Vector.empty), readings),
      readDormancy = _ => ListDormancyPeriodsResult.ReadFailed(failure)
    )
    val previous = monitor.current

    val result = monitor.refreshAll()

    assertEquals(result, RefreshAttentionResult.RefreshFailed(failure))
    assertEquals(monitor.current, previous)

  test("should subtract touching dormancy periods from watering cadence"):
    val end     = referenceTime.minusSeconds(86400)
    val middle  = end.minusSeconds(86400)
    val old     = middle.minusSeconds(86420)
    val endDay  = LocalDate.of(2025, 12, 31)
    val periods = Vector(
      DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), endDay.minusDays(2), endDay.minusDays(1).some),
      DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), endDay.minusDays(1), endDay.some)
    )
    val samples = GetAttentionSamplesResult.Read(Vector(PlantAttentionSample(plant.id, Vector.empty)))
    val windows = Map(
      unbounded.copy(maybeFromInclusive = end.some) -> ReadWateringsResult.Read(Vector(end.plusSeconds(20), end.plusSeconds(10), end)),
      unbounded.copy(maybeUntilExclusive = middle.minusSeconds(86400).some) -> ReadWateringsResult.Read(Vector(old, old.minusSeconds(10)))
    )
    val refs    = Refs()
    val monitor = buildMonitor(refs, getAttentionSamplesResults = Vector(samples), periods = Map(plant.id -> periods), windowResults = windows)

    assertEquals(refs.getAttentionSamplesRequests.get(), Vector(20, 17))
    assertEquals(monitor.current.plants.map(_.watering), Vector(WateringAttention.Overdue(5, 12500.millis, 86380.seconds)))

  extension (instant: Instant)
    private def +(duration: FiniteDuration) = instant.plus(duration.toJava)
    private def -(duration: FiniteDuration) = instant.minus(duration.toJava)

  private case class Refs(
      getAttentionSamplesRequests: AtomicReference[Vector[WateringSampleSize]] = AtomicReference(Vector.empty)
  )

  private val minSampleCount: MinimumWateringSamples = 5
  private val historySize: WateringSampleSize        = 20
  private val overdueGracePeriod: FiniteDuration     = 24.hours

  private enum GetAttentionSamplesResult:
    case Read(samples: Vector[PlantAttentionSample])
    case ReadFailed(reason: Throwable)

  private def buildMonitor(
      refs: Refs = Refs(),
      now: () => Instant = () => referenceTime,
      getAttentionSamplesResults: Vector[GetAttentionSamplesResult] = Vector(GetAttentionSamplesResult.Read(Vector.empty)),
      periods: Map[PlantId, Vector[DormancyPeriod]] = Map.empty,
      windowResults: Map[WateringWindow, ReadWateringsResult] = Map.empty,
      readDormancy: PlantId => ListDormancyPeriodsResult = _ => ListDormancyPeriodsResult.Read(Vector.empty)
  ) =
    val listPeriods = (id: PlantId) => periods.get(id).fold(readDormancy(id))(ListDormancyPeriodsResult.Read.apply)
    startMonitor(refs, now, getAttentionSamplesResults, listPeriods, windowResults) match
      case StartAttentionResult.Started(monitor)    => monitor
      case StartAttentionResult.StartFailed(reason) => fail(s"expected attention monitor to start: $reason")

  private def startMonitor(
      refs: Refs,
      now: () => Instant,
      getAttentionSamplesResults: Vector[GetAttentionSamplesResult],
      readDormancy: PlantId => ListDormancyPeriodsResult,
      windowResults: Map[WateringWindow, ReadWateringsResult]
  ) =
    val readIndex = AtomicInteger()
    val samples   = AtomicReference(Vector.empty[PlantAttentionSample])
    val store     = new PlantAttentionStore:
      override def listActivePlants(): ListAttentionPlantsResult =
        getAttentionSamplesResults
          .lift(readIndex.getAndIncrement())
          .orElse(getAttentionSamplesResults.lastOption)
          .getOrElse(fail("missing sample fixture")) match
          case GetAttentionSamplesResult.Read(found) =>
            samples.set(found)
            ListAttentionPlantsResult.Read(found.map(sample => AttentionPlant(sample.plantId, Instant.EPOCH)))
          case GetAttentionSamplesResult.ReadFailed(reason) => ListAttentionPlantsResult.ReadFailed(reason)
      override def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult =
        val _ = refs.getAttentionSamplesRequests.updateAndGet(_ :+ limit)
        windowResults.get(window).getOrElse:
          assertEquals(window, unbounded)
          val dates = samples.get().find(_.plantId.equals(plant)).toVector.flatMap(_.wateringDates)
          ReadWateringsResult.Read(dates)
    val dormancy = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult                                    = readDormancy(plant)
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult                 = fail("unexpected write")
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult = fail("unexpected write")
    PlantAttentionMonitor.make(PlantAttentionMonitor.Settings(minSampleCount, historySize, overdueGracePeriod))(using store, dormancy, () => now())
