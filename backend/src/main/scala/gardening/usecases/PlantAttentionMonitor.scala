package gardening.usecases

import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.option.*
import cats.syntax.traverse.*
import gardening.capabilities.{Clock, Logger}
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.attention.WateringHistory.*
import gardening.domain.plants.DormancyDay
import gardening.ports.DormancyStore.ListDormancyPeriodsResult
import gardening.ports.PlantAttentionReader.{ListAttentionPlantsResult, ReadWateringsResult}
import gardening.ports.{DormancyStore, PlantAttentionMonitorMetricsApi, PlantAttentionReader}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.Positive

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*
import scala.util.chaining.scalaUtilChainingOps

import PlantAttentionMonitor.RefreshAttentionResult
import language.experimental.captureChecking

trait PlantAttentionMonitor:
  def current: AttentionProjection
  def refreshAll(): RefreshAttentionResult

object PlantAttentionMonitor:

  enum RefreshAttentionResult:
    case Refreshed(projection: AttentionProjection)
    case RefreshFailed(reason: Throwable)

  enum StartAttentionResult[+Monitor]:
    case Started(monitor: Monitor)
    case StartFailed(reason: Throwable)

  final case class Settings(minSampleCount: MinimumWateringSamples, historySize: WateringSampleSize, overdueGracePeriod: FiniteDuration)

  final private case class ClosedDormancyInterval(startedAt: Instant, endedAt: Instant)

  def make(settings: Settings)(using
      store: PlantAttentionReader^,
      dormancy: DormancyStore^,
      clock: Clock^
  )(using
      log: Logger^,
      metrics: PlantAttentionMonitorMetricsApi^
  ): StartAttentionResult[PlantAttentionMonitor^{store, dormancy, clock, log, metrics}] =
    val monitor = LivePlantAttentionMonitor(settings)
    monitor.refreshAll() match
      case _: RefreshAttentionResult.Refreshed         => StartAttentionResult.Started(monitor)
      case RefreshAttentionResult.RefreshFailed(cause) =>
        StartAttentionResult.StartFailed[PlantAttentionMonitor^{store, dormancy, clock, log, metrics}](cause)

  final private class LivePlantAttentionMonitor(settings: Settings)(using store: PlantAttentionReader^, dormancy: DormancyStore^, clock: Clock^)(using
      log: Logger^,
      metrics: PlantAttentionMonitorMetricsApi^
  ) extends PlantAttentionMonitor:
    private val currentProjection = AtomicReference(AttentionProjection(Instant.EPOCH, Vector.empty))

    override def current: AttentionProjection = currentProjection.get()

    override def refreshAll(): RefreshAttentionResult = synchronized:
      computeProjection match
        case Left(reason)      => RefreshAttentionResult.RefreshFailed(reason).tap(_ => log.errorWithCause("refresh attention", reason))
        case Right(projection) =>
          val previousLevels = currentProjection.get().plants.map(p => p.plantId -> p.watering.level).toMap
          currentProjection.set(projection)
          logLevelTransitions(projection, previousLevels)
          recordWateringMetrics(projection)
          RefreshAttentionResult.Refreshed(projection)

    private def computeProjection =
      val measuredAt = clock.now()
      store.listActivePlants() match
        case ListAttentionPlantsResult.Read(plants) =>
          plants.traverse(assessPlant(_, measuredAt)).map(assessments => AttentionProjection(measuredAt, assessments.flatten))
        case ListAttentionPlantsResult.ReadFailed(reason) => reason.asLeft[AttentionProjection]

    private def assessPlant(plant: AttentionPlant, measuredAt: Instant) =
      dormancy.listPeriods(plant.id) match
        case ListDormancyPeriodsResult.ReadFailed(reason)                                      => reason.asLeft[Option[PlantAttention]]
        case ListDormancyPeriodsResult.Read(periods) if periods.exists(_.maybeEndedAt.isEmpty) => none[PlantAttention].asRight[Throwable]
        case ListDormancyPeriodsResult.Read(periods)                                           =>
          val closedIntervals = periods.flatMap: period =>
            period.maybeEndedAt.map: end =>
              ClosedDormancyInterval(DormancyDay.toMidnightInstant(period.startedAt), DormancyDay.toMidnightInstant(end))
          sampleWaterings(plant.id, buildWateringWindows(closedIntervals), Vector.empty).map: wateringDates =>
            buildPlantAttention(PlantAttentionSample(plant.id, wateringDates), measuredAt, closedIntervals).some

    private def buildWateringWindows(periods: Vector[ClosedDormancyInterval]) =
      val starts = None +: periods.map(_.endedAt.some)
      val ends   = periods.map(_.startedAt.some) :+ None
      starts.zip(ends).reverseIterator.collect:
        case (maybeStart, maybeEnd) if !maybeStart.exists(start => maybeEnd.exists(end => !start.isBefore(end))) =>
          WateringWindow(maybeStart, maybeEnd)
      .toList

    private def sampleWaterings(plant: PlantId, remaining: List[WateringWindow], dates: WateringHistory): Either[Throwable, WateringHistory] =
      remaining.foldLeft[Either[Throwable, WateringHistory]](dates.asRight[Throwable]):
        case (sampleResult, window) =>
          sampleResult.flatMap: sampled =>
            val size = settings.historySize - sampled.size
            if size <= 0 then sampled.asRight[Throwable]
            else
              store.readWaterings(plant, window, size.assume[Positive]) match
                case ReadWateringsResult.Read(found)        => (sampled ++ found).asRight[Throwable]
                case ReadWateringsResult.ReadFailed(reason) => reason.asLeft[WateringHistory]

    private def buildPlantAttention(sample: PlantAttentionSample, measuredAt: Instant, closed: Vector[ClosedDormancyInterval]) =
      val dates       = sample.wateringDates
      val sampleCount = dates.sampleCount
      val watering    =
        dates.headOption match
          case None                 => WateringAttention.Unavailable(sampleCount, none)
          case Some(latestWatering) =>
            val timeSinceWatering = measureActiveElapsedTime(latestWatering, measuredAt, closed)
            if sampleCount < settings.minSampleCount then WateringAttention.Unavailable(sampleCount, timeSinceWatering.some)
            else assessWatering(dates, sampleCount, timeSinceWatering, closed)
      PlantAttention(sample.plantId, watering)

    private def assessWatering(
        dates: Vector[Instant],
        sampleCount: WateringSampleCount,
        timeSinceWatering: FiniteDuration,
        closed: Vector[ClosedDormancyInterval]
    ) =
      val intervals = dates.reverse.sliding(2).flatMap: window =>
        window.headOption.zip(window.lastOption).map((previous, current) => measureActiveElapsedTime(previous, current, closed))
      val average = intervals.foldLeft(Duration.Zero)(_ + _) / (dates.size - 1L)
      if timeSinceWatering >= average + settings.overdueGracePeriod then WateringAttention.RedAlert(sampleCount, average, timeSinceWatering)
      else if timeSinceWatering > average then WateringAttention.Overdue(sampleCount, average, timeSinceWatering)
      else WateringAttention.Current(sampleCount, average, timeSinceWatering)

    private def logLevelTransitions(projection: AttentionProjection, previousLevels: Map[PlantId, AttentionLevel]) =
      val transitions = projection.plants.flatMap: plant =>
        val nextLevel = plant.watering.level
        previousLevels.get(plant.plantId).filter(_ =!= nextLevel).map(previousLevel => s"${plant.plantId.value}:$previousLevel->$nextLevel")
      if transitions.nonEmpty then log.info(s"attention changed ${transitions.mkString(",")}")

    private def recordWateringMetrics(projection: AttentionProjection) =
      projection.plants.foreach:
        case PlantAttention(plantId, available: WateringAttention.Available) =>
          metrics.setWateringUrgencyRatio(plantId, available.elapsed.toNanos.toDouble / available.averageInterval.toNanos.toDouble)
          metrics.setWateringCadence(plantId, available.averageInterval)
        case _: PlantAttention => ()

    private def measureActiveElapsedTime(previous: Instant, current: Instant, closed: Vector[ClosedDormancyInterval]) =
      val inactive = closed.iterator.map: interval =>
        val from  = if interval.startedAt.isAfter(previous) then interval.startedAt else previous
        val until = if interval.endedAt.isBefore(current) then interval.endedAt else current
        math.max(0L, ChronoUnit.MILLIS.between(from, until))
      (ChronoUnit.MILLIS.between(previous, current) - inactive.sum).millis
