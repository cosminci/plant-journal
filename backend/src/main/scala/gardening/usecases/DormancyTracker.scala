package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.capabilities.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantStore.ReadPlantResult
import gardening.ports.{DormancyStore, PlantStore}

import java.time.LocalDate
import scala.util.chaining.scalaUtilChainingOps

import DormancyTracker.{EditDormancyResult, ReadDormancyHistoryResult}
import language.experimental.captureChecking

trait DormancyTracker:
  def readHistory(plant: PlantId): ReadDormancyHistoryResult
  def edit(plant: PlantId, edit: DormancyEdit): EditDormancyResult

object DormancyTracker:

  enum ReadDormancyHistoryResult:
    case Listed(periods: Vector[DormancyPeriod])
    case PlantMissing
    case ReadFailed(reason: Throwable)

  enum EditDormancyResult:
    case Edited(periods: Vector[DormancyPeriod])
    case PlantMissing, PlantArchived, InvalidDates
    case EditFailed(reason: Throwable)

  def make(using
      store: DormancyStore^,
      plantStore: PlantStore^,
      ids: IdGenerator^,
      clock: Clock^,
      lock: ExclusiveLock^,
      refreshAttention: () => Unit
  )(using log: Logger^): DormancyTracker^{store, plantStore, ids, clock, lock, refreshAttention, log} =
    new LiveDormancyTracker

  final private class LiveDormancyTracker(using
      store: DormancyStore^,
      plantStore: PlantStore^,
      ids: IdGenerator^,
      clock: Clock^,
      lock: ExclusiveLock^,
      refreshAttention: () => Unit
  )(using log: Logger^) extends DormancyTracker:

    override def readHistory(plant: PlantId): ReadDormancyHistoryResult =
      plantStore.read(plant) match
        case ReadPlantResult.RecordMissing      => ReadDormancyHistoryResult.PlantMissing
        case ReadPlantResult.ReadFailed(reason) => reportReadFailure(reason)
        case _: ReadPlantResult.Found           =>
          store.listPeriods(plant) match
            case ListDormancyPeriodsResult.Read(periods)      => ReadDormancyHistoryResult.Listed(periods)
            case ListDormancyPeriodsResult.ReadFailed(reason) => reportReadFailure(reason)

    private def reportReadFailure(reason: Throwable): ReadDormancyHistoryResult =
      log.error("read dormancy", reason)
      ReadDormancyHistoryResult.ReadFailed(reason)

    override def edit(plant: PlantId, edit: DormancyEdit): EditDormancyResult =
      val editResult = lock.exclusively:
        plantStore.read(plant) match
          case ReadPlantResult.RecordMissing                                                             => EditDormancyResult.PlantMissing
          case ReadPlantResult.ReadFailed(reason)                                                        => reportEditFailure(reason)
          case ReadPlantResult.Found(storedPlant) if storedPlant.details.status === PlantStatus.Archived => EditDormancyResult.PlantArchived
          case ReadPlantResult.Found(storedPlant)                                                        =>
            store.listPeriods(plant) match
              case ListDormancyPeriodsResult.Read(periods)      => changeDormancy(storedPlant, periods, edit)
              case ListDormancyPeriodsResult.ReadFailed(reason) => reportEditFailure(reason)
      editResult.tap:
        case _: EditDormancyResult.Edited =>
          log.info(s"dormancy edited ${plant.value}")
          refreshAttention()
        case _ => ()

    private def reportEditFailure(reason: Throwable) =
      log.error("edit dormancy", reason)
      EditDormancyResult.EditFailed(reason)

    private def changeDormancy(plant: Plant, periods: Vector[DormancyPeriod], edit: DormancyEdit) =
      val today      = DormancyDay.fromInstant(clock.now())
      val registered = DormancyDay.fromInstant(plant.registeredAt)
      edit match
        case DormancyEdit.Start =>
          val maybeEarliest = periods.lastOption.fold(registered.some)(_.maybeEndedAt)
          if maybeEarliest.exists(from => !today.isBefore(from)) then
            val period = DormancyPeriod(DormancyPeriodId(ids.nextId().toString), today, maybeEndedAt = None)
            toEditResult(store.insertPeriod(plant.id, period), periods :+ period)
          else EditDormancyResult.InvalidDates
        case DormancyEdit.End =>
          periods.lastOption.filter(_.maybeEndedAt.isEmpty) match
            case Some(period) => revise(plant, periods, NonEmptyList.one(period.copy(maybeEndedAt = today.some)), registered, today)
            case None         => EditDormancyResult.InvalidDates
        case DormancyEdit.CorrectDates(updates) if preservesDormancyStatus(periods, updates) =>
          revise(plant, periods, updates, registered, today)
        case _: DormancyEdit.CorrectDates => EditDormancyResult.InvalidDates

    private def preservesDormancyStatus(periods: Vector[DormancyPeriod], updates: NonEmptyList[DormancyPeriod]) =
      val existing = periods.map(period => period.id -> period).toMap
      updates.forall(period => existing.get(period.id).exists(_.maybeEndedAt.isDefined === period.maybeEndedAt.isDefined))

    private def revise(
        plant: Plant,
        periods: Vector[DormancyPeriod],
        updates: NonEmptyList[DormancyPeriod],
        registered: LocalDate,
        today: LocalDate
    ) =
      val changes = updates.toList.map(period => period.id -> period).toMap
      val revised = periods.map(period => changes.getOrElse(period.id, period))
      if changes.size === updates.length && hasValidDates(revised, registered, today) then
        toEditResult(store.updatePeriods(plant.id, updates), revised)
      else EditDormancyResult.InvalidDates

    private def hasValidDates(periods: Vector[DormancyPeriod], registeredAt: LocalDate, now: LocalDate) =
      periods.zipWithIndex.forall: (period, index) =>
        val maybeEarliest = if index === 0 then registeredAt.some else periods.lift(index - 1).flatMap(_.maybeEndedAt)
        maybeEarliest.exists(from => !period.startedAt.isBefore(from)) &&
        !period.startedAt.isAfter(now) &&
        period.maybeEndedAt.forall(end => !end.isBefore(period.startedAt) && !end.isAfter(now))

    private def toEditResult(writeResult: WriteDormancyResult, periods: Vector[DormancyPeriod]) = writeResult match
      case WriteDormancyResult.Written             => EditDormancyResult.Edited(periods)
      case WriteDormancyResult.WriteFailed(reason) => reportEditFailure(reason)
