package gardening.usecases

import gardening.usecases.PlantAttentionMonitor.StartAttentionResult

import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantAttentionReader.{ListAttentionPlantsResult, ReadWateringsResult}
import gardening.usecases.PlantAttentionMonitor.RefreshAttentionResult
import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.plants.*
import gardening.ports.{DormancyStore, PlantAttentionReader, PlantAttentionMonitorMetricsApi}
import gardening.capabilities.TestImplicits
import io.github.iltotore.iron.autoRefine

import language.experimental.captureChecking

import java.time.{Instant, LocalDate}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.duration.*
import scala.jdk.DurationConverters.*

class PlantAttentionMonitorComponentTest extends munit.FunSuite with TestImplicits:

  test(s"should return ${WateringAttention.Current} immediately after construction before any refresh"):
    val plantId         = PlantId(buildUuid(1).toString)
    val measurementTime = Instant.parse("2026-01-01T00:00:00Z")
    val averageInterval = 1.day
    val elapsed         = 12.hours
    val latestWatering  = measurementTime - elapsed
    val wateringDates   = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val monitor         = buildPlantAttentionMonitor(
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(AttentionPlant(plantId, Instant.EPOCH)))),
      wateringsResults = Vector(Map(plantId -> ReadWateringsResult.Read(wateringDates)))
    )

    val watering = WateringAttention.Current(sampleCount = 5, averageInterval = averageInterval, elapsed = elapsed)
    val expected = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plantId, watering)))
    assertEquals(monitor.current, expected)

  private val referenceTime = Instant.parse("2026-01-01T00:00:00Z")
  private val plant         = AttentionPlant(PlantId(buildUuid(1).toString), Instant.EPOCH)
  private val unbounded     = WateringWindow(maybeFromInclusive = None, maybeUntilExclusive = None)

  test(s"should return ${WateringAttention.Unavailable} when a plant has fewer than five recorded waterings"):
    val measurementTime      = referenceTime
    val wateringInterval     = 1.day
    val elapsedSinceWatering = 12.hours
    val latestWatering       = measurementTime - elapsedSinceWatering
    val wateringDates        = Vector.tabulate(4)(index => latestWatering - wateringInterval * index.toLong)
    val refs                 = Refs()
    val monitor              = buildPlantAttentionMonitor(
      refs,
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
    )
    val expectedWatering   = WateringAttention.Unavailable(sampleCount = 4, maybeElapsed = elapsedSinceWatering.some)
    val expectedProjection = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)
    assertEquals(refs.requestedWateringLimits.get(), Vector(20))

  test("should classify watering attention by elapsed time across the Current/Overdue/RedAlert boundaries"):
    val averageInterval = 1.day
    val firstOverdue    = averageInterval + 1.milli
    val lastOverdue     = averageInterval + 24.hours - 1.milli
    val firstRedAlert   = averageInterval + 24.hours
    val afterRedAlert   = firstRedAlert + 1.milli
    case class AttentionCase(elapsed: FiniteDuration, expected: WateringAttention)
    val current       = WateringAttention.Current(sampleCount = 5, averageInterval = averageInterval, elapsed = averageInterval)
    val overdueStart  = WateringAttention.Overdue(sampleCount = 5, averageInterval = averageInterval, elapsed = firstOverdue)
    val overdueEnd    = WateringAttention.Overdue(sampleCount = 5, averageInterval = averageInterval, elapsed = lastOverdue)
    val redAlertStart = WateringAttention.RedAlert(sampleCount = 5, averageInterval = averageInterval, elapsed = firstRedAlert)
    val redAlertAfter = WateringAttention.RedAlert(sampleCount = 5, averageInterval = averageInterval, elapsed = afterRedAlert)
    val cases         = Vector(
      AttentionCase(elapsed = averageInterval, expected = current),
      AttentionCase(elapsed = firstOverdue, expected = overdueStart),
      AttentionCase(elapsed = lastOverdue, expected = overdueEnd),
      AttentionCase(elapsed = firstRedAlert, expected = redAlertStart),
      AttentionCase(elapsed = afterRedAlert, expected = redAlertAfter)
    )

    val actual = cases.map: scenario =>
      val latestWatering = referenceTime - scenario.elapsed
      val wateringDates  = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
      buildPlantAttentionMonitor(
        now = () => referenceTime,
        activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
        wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
      ).current

    val expected =
      cases.map(scenario => AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, scenario.expected))))

    assertEquals(actual, expected)

  test("should publish an empty projection when there are no active plants"):
    val monitor            = buildPlantAttentionMonitor()
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector.empty)

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Unavailable} when a plant has no watering samples"):
    val monitor            = buildPlantAttentionMonitor(activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))))
    val expectedWatering   = WateringAttention.Unavailable(sampleCount = 0, maybeElapsed = none)
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Current} when watering timestamps and elapsed time are equal"):
    val wateringDates = Vector.fill(5)(referenceTime)
    val monitor       = buildPlantAttentionMonitor(
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
    )
    val expectedWatering   = WateringAttention.Current(sampleCount = 5, averageInterval = 0.millis, elapsed = 0.millis)
    val expectedProjection = AttentionProjection(measuredAt = referenceTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Overdue} when equal watering timestamps have positive elapsed time"):
    val measurementTime = referenceTime + 1.milli
    val wateringDates   = Vector.fill(5)(referenceTime)
    val monitor         = buildPlantAttentionMonitor(
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
    )
    val expectedWatering   = WateringAttention.Overdue(sampleCount = 5, averageInterval = 0.millis, elapsed = 1.milli)
    val expectedProjection = AttentionProjection(measuredAt = measurementTime, plants = Vector(PlantAttention(plant.id, expectedWatering)))

    assertEquals(monitor.current, expectedProjection)

  test(s"should return ${WateringAttention.Overdue} then ${WateringAttention.RedAlert} as refreshes advance without new waterings"):
    val initialMeasurementTime = referenceTime
    val averageInterval        = 1.day
    val initialElapsed         = 12.hours
    val latestWatering         = initialMeasurementTime - initialElapsed
    val wateringDates          = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val currentTime            = AtomicReference(initialMeasurementTime)
    val monitor                = buildPlantAttentionMonitor(
      now = () => currentTime.get(),
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
    )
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
    val measurementTime      = referenceTime
    val averageInterval      = 1.day
    val elapsedSinceWatering = 12.hours
    val latestWatering       = measurementTime - elapsedSinceWatering
    val beforeWateringDates  = Vector.tabulate(4)(index => latestWatering - averageInterval * index.toLong)
    val afterWateringDates   = Vector.tabulate(5)(index => latestWatering - averageInterval * index.toLong)
    val wateringResponses    = Vector(
      Map(plant.id -> ReadWateringsResult.Read(beforeWateringDates)),
      Map(plant.id -> ReadWateringsResult.Read(afterWateringDates))
    )
    val monitor = buildPlantAttentionMonitor(
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = wateringResponses
    )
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
    val afterRemovalDates    = Vector.tabulate(4)(index => latestWatering - averageInterval * index.toLong)
    val wateringResponses    = Vector(
      Map(plant.id -> ReadWateringsResult.Read(beforeRemovalDates)),
      Map(plant.id -> ReadWateringsResult.Read(afterRemovalDates))
    )
    val monitor = buildPlantAttentionMonitor(
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      wateringsResults = wateringResponses
    )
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
    val failure              = RuntimeException("store down")
    val monitor              = buildPlantAttentionMonitor(
      now = () => measurementTime,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant)), ListAttentionPlantsResult.ReadFailed(failure)),
      wateringsResults = Vector(Map(plant.id -> ReadWateringsResult.Read(wateringDates)))
    )
    val initialProjection = monitor.current

    val expectedRefreshResult = RefreshAttentionResult.RefreshFailed(failure)

    assertEquals(monitor.refreshAll(), expectedRefreshResult)
    assertEquals(monitor.current, initialProjection)

  test("should exclude a plant no longer listed as active after refresh"):
    val remainingPlant       = plant.copy(id = PlantId(buildUuid(2).toString))
    val activePlantResponses = Vector(
      ListAttentionPlantsResult.Read(Vector(plant, remainingPlant)),
      ListAttentionPlantsResult.Read(Vector(remainingPlant))
    )
    val monitor = buildPlantAttentionMonitor(
      activePlantsResults = activePlantResponses
    )
    val initialProjection = monitor.current
    val refreshResult     = monitor.refreshAll()
    val currentProjection = monitor.current

    val remainingAttention = PlantAttention(
      remainingPlant.id,
      WateringAttention.Unavailable(sampleCount = 0, maybeElapsed = none)
    )
    val expectedProjection = AttentionProjection(referenceTime, Vector(remainingAttention))

    assertEquals(initialProjection.plants.map(_.plantId), Vector(plant.id, remainingPlant.id))
    assertEquals(refreshResult, RefreshAttentionResult.Refreshed(expectedProjection))
    assertEquals(currentProjection, expectedProjection)

  test("should exclude the waterings in a closed dormancy period"):
    val end     = referenceTime.minusSeconds(86400)
    val start   = end.minusSeconds(86400)
    val id      = DormancyPeriodId(buildUuid(1).toString)
    val closed  = DormancyPeriod(id, LocalDate.of(2025, 12, 30), LocalDate.of(2025, 12, 31).some)
    val windows = Map(
      unbounded.copy(maybeFromInclusive = end.some)    -> ReadWateringsResult.Read(Vector(end)),
      unbounded.copy(maybeUntilExclusive = start.some) -> ReadWateringsResult.Read(Vector(start.minusSeconds(1)))
    )
    val refs  = Refs()
    val awake = buildPlantAttentionMonitor(
      refs,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      periods = Map(plant.id -> Vector(closed)),
      windowResults = windows
    )

    assertEquals(awake.current.plants.map(_.watering), Vector(WateringAttention.Unavailable(2, 86400.seconds.some)))
    assertEquals(refs.requestedWateringLimits.get(), Vector(20, 19))

  test("should omit a plant while its dormancy period is open"):
    val open = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), LocalDate.of(2025, 12, 30), maybeEndedAt = None)
    val refs = Refs()

    val monitor = buildPlantAttentionMonitor(
      refs,
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
      periods = Map(plant.id -> Vector(open))
    )

    assertEquals(monitor.current.plants, Vector.empty)
    assertEquals(refs.requestedWateringLimits.get(), Vector.empty)

  test("should fail construction when the initial projection cannot be materialized"):
    val failure = RuntimeException("store down")
    val store   = new PlantAttentionReader:
      def listActivePlants(): ListAttentionPlantsResult = ListAttentionPlantsResult.ReadFailed(failure)
      def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult =
        fail("waterings must not be read after the plant list fails")
    val dormancy = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult                    = fail("dormancy must not be read after the plant list fails")
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult = fail("unexpected write")
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult = fail("unexpected write")
    val metrics = new PlantAttentionMonitorMetricsApi:
      def setWateringUrgencyRatio(plant: PlantId, ratio: Double): Unit      = ()
      def setWateringCadence(plant: PlantId, cadence: FiniteDuration): Unit = ()
    val settings = PlantAttentionMonitor.Settings(minSampleCount = 5, historySize = 20, overdueGracePeriod = 24.hours)

    val result = PlantAttentionMonitor.make(settings)(using store, dormancy, () => referenceTime)(using log, metrics)

    assertEquals(result, StartAttentionResult.StartFailed(failure))

  test("should preserve the last projection if an eligible watering window cannot be read"):
    val failure = RuntimeException("watering read failed")
    val monitor = buildPlantAttentionMonitor(
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector.empty), ListAttentionPlantsResult.Read(Vector(plant))),
      windowResults = Map(unbounded -> ReadWateringsResult.ReadFailed(failure))
    )
    val previous = monitor.current
    assertEquals(monitor.refreshAll(), RefreshAttentionResult.RefreshFailed(failure))
    assertEquals(monitor.current, previous)

  test("should preserve the projection if dormancy periods cannot be read"):
    val failure = RuntimeException("dormancy read failed")
    val monitor = buildPlantAttentionMonitor(
      activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector.empty), ListAttentionPlantsResult.Read(Vector(plant))),
      dormancyResult = ListDormancyPeriodsResult.ReadFailed(failure)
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
    val windows = Map(
      unbounded.copy(maybeFromInclusive = end.some) -> ReadWateringsResult.Read(Vector(end.plusSeconds(20), end.plusSeconds(10), end)),
      unbounded.copy(maybeUntilExclusive = middle.minusSeconds(86400).some) -> ReadWateringsResult.Read(Vector(old, old.minusSeconds(10)))
    )
    val refs    = Refs()
    val monitor =
      buildPlantAttentionMonitor(
        refs,
        activePlantsResults = Vector(ListAttentionPlantsResult.Read(Vector(plant))),
        periods = Map(plant.id -> periods),
        windowResults = windows
      )

    assertEquals(refs.requestedWateringLimits.get(), Vector(20, 17))
    assertEquals(monitor.current.plants.map(_.watering), Vector(WateringAttention.Overdue(5, 12500.millis, 86380.seconds)))

  extension (instant: Instant)
    private def +(duration: FiniteDuration) = instant.plus(duration.toJava)
    private def -(duration: FiniteDuration) = instant.minus(duration.toJava)

  private case class Refs(
      requestedWateringLimits: AtomicReference[Vector[WateringSampleSize]] = AtomicReference(Vector.empty)
  )

  private val minSampleCount: MinimumWateringSamples = 5
  private val historySize: WateringSampleSize        = 20
  private val overdueGracePeriod: FiniteDuration     = 24.hours

  private def buildPlantAttentionMonitor(
      refs: Refs = Refs(),
      now: () => Instant = () => referenceTime,
      activePlantsResults: Vector[ListAttentionPlantsResult] = Vector(ListAttentionPlantsResult.Read(Vector.empty)),
      wateringsResults: Vector[Map[PlantId, ReadWateringsResult]] = Vector(Map.empty),
      periods: Map[PlantId, Vector[DormancyPeriod]] = Map.empty,
      windowResults: Map[WateringWindow, ReadWateringsResult] = Map.empty,
      dormancyResult: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty)
  ) =
    val readIndex = AtomicInteger()
    val store     = new PlantAttentionReader:
      override def listActivePlants(): ListAttentionPlantsResult =
        activePlantsResults
          .lift(readIndex.getAndIncrement())
          .orElse(activePlantsResults.lastOption)
          .getOrElse(fail("missing active plant response"))
      override def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult =
        val _ = refs.requestedWateringLimits.updateAndGet(_ :+ limit)
        windowResults.get(window).getOrElse:
          assertEquals(window, unbounded)
          val results = wateringsResults.lift(readIndex.get() - 1).orElse(wateringsResults.lastOption).getOrElse(fail("missing watering response"))
          results.getOrElse(plant, ReadWateringsResult.Read(Vector.empty))
    val dormancy = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult = periods.get(plant).fold(dormancyResult)(ListDormancyPeriodsResult.Read.apply)
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult                 = fail("unexpected write")
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult = fail("unexpected write")
    val metrics = new PlantAttentionMonitorMetricsApi:
      def setWateringUrgencyRatio(plant: PlantId, ratio: Double): Unit      = ()
      def setWateringCadence(plant: PlantId, cadence: FiniteDuration): Unit = ()
    PlantAttentionMonitor.make(PlantAttentionMonitor.Settings(minSampleCount, historySize, overdueGracePeriod))(using store, dormancy, () => now())(
      using
      log,
      metrics
    ) match
      case StartAttentionResult.Started(monitor)    => monitor
      case StartAttentionResult.StartFailed(reason) => fail(s"expected attention monitor to start: $reason")
