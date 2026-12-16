package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.capabilities.Clock
import gardening.capabilities.ExclusiveLock
import gardening.capabilities.IdGenerator
import gardening.capabilities.Logger
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.DormancyStore
import gardening.ports.DormancyStore.ListDormancyPeriodsResult
import gardening.ports.DormancyStore.WriteDormancyResult
import gardening.ports.PlantManagerMetricsApi
import gardening.ports.PlantStore
import gardening.ports.PlantStore.AddPlantResult
import gardening.ports.PlantStore.CountArchivedPlantsResult
import gardening.ports.PlantStore.ListPlantsResult
import gardening.ports.PlantStore.ReadPlantResult
import gardening.ports.PlantStore.UpdatePlantResult
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult
import monocle.syntax.all.*

import java.time.LocalDate
import scala.util.chaining.scalaUtilChainingOps

import PlantManager.ArchivePlantResult
import PlantManager.CreatePlantResult
import PlantManager.EditPlantResult
import PlantManager.ReadDormancyHistoryResult
import PlantManager.EditDormancyResult
import language.experimental.captureChecking

trait PlantManager:
  def create(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult
  def list(status: PlantStatus): ListPlantsResult
  def countArchived: CountArchivedPlantsResult
  def edit(plant: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): EditPlantResult
  def archive(plant: PlantId): ArchivePlantResult
  def readDormancyHistory(plant: PlantId): ReadDormancyHistoryResult
  def editDormancy(plant: PlantId, edit: DormancyEdit): EditDormancyResult

object PlantManager:

  enum ArchivePlantResult:
    case Archived
    case PlantMissing, PlantArchived
    case ArchiveFailed(reason: Throwable)

  enum CreatePlantResult:
    case Created(plant: Plant)
    case UnknownComponent
    case CatalogReadFailed(reason: Throwable)
    case CreateFailed(reason: Throwable)

  enum EditPlantResult:
    case Edited(plant: Plant)
    case PlantMissing
    case PlantArchived
    case UnknownComponent
    case CatalogReadFailed(reason: Throwable)
    case EditFailed(reason: Throwable)

  enum ReadDormancyHistoryResult:
    case Listed(periods: Vector[DormancyPeriod])
    case PlantMissing
    case ReadFailed(reason: Throwable)

  enum EditDormancyResult:
    case Edited(periods: Vector[DormancyPeriod])
    case PlantMissing, PlantArchived, InvalidDates
    case EditFailed(reason: Throwable)

  def make(using
      store: PlantStore^,
      dormancy: DormancyStore^,
      substrateCatalog: SubstrateCatalog^,
      ids: IdGenerator^,
      clock: Clock^,
      lock: ExclusiveLock^,
      refreshAttention: () => Unit
  )(using
      log: Logger^,
      metrics: PlantManagerMetricsApi^
  ): PlantManager^{store, dormancy, substrateCatalog, ids, clock, lock, refreshAttention, log, metrics} =
    new LivePlantManager

  final private class LivePlantManager(using
      store: PlantStore^,
      dormancy: DormancyStore^,
      substrateCatalog: SubstrateCatalog^,
      ids: IdGenerator^,
      clock: Clock^,
      lock: ExclusiveLock^,
      refreshAttention: () => Unit
  )(using log: Logger^, metrics: PlantManagerMetricsApi^) extends PlantManager:

    override def create(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult =
      findUnavailableComponents(substrate) match
        case FindUnavailableComponentsResult.ReadFailed(reason) =>
          CreatePlantResult.CatalogReadFailed(reason).tap(_ => log.error("create plant", reason))
        case FindUnavailableComponentsResult.Checked(unavailable) =>
          if unavailable.nonEmpty then CreatePlantResult.UnknownComponent
          else persistNewPlant(PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active))

    private def findUnavailableComponents(substrate: Substrate) =
      substrateCatalog.findUnavailableComponents(substrate.parts.iterator.map(_.componentId).toSet)

    private def persistNewPlant(details: PlantDetails) =
      val plant = Plant(PlantId(ids.nextId().toString), details, clock.now())
      store.add(plant) match
        case AddPlantResult.Added =>
          log.info(s"plant created ${plant.id.value}")
          details.substrate.parts.foreach(part => metrics.incrementSubstrateComponent(part.componentId))
          CreatePlantResult.Created(plant)
        case AddPlantResult.AddFailed(reason) => CreatePlantResult.CreateFailed(reason).tap(_ => log.error("create plant", reason))

    override def list(status: PlantStatus): ListPlantsResult =
      store.list(status).tap:
        case ListPlantsResult.ReadFailed(reason)   => log.error("get plants", reason)
        case ListPlantsResult.Listed(listedPlants) =>
          metrics.setPlantsCount(status, listedPlants.size.toLong)
          metrics.setPlantsDisplayNames(status, listedPlants.map(pairPlantIdWithDisplayName))

    override def countArchived: CountArchivedPlantsResult =
      store.countArchived.tap:
        case CountArchivedPlantsResult.ReadFailed(reason) => log.error("get archived count", reason)
        case CountArchivedPlantsResult.Counted(count)     => metrics.setPlantsCount(PlantStatus.Archived, count)

    override def readDormancyHistory(plant: PlantId): ReadDormancyHistoryResult =
      store.read(plant) match
        case ReadPlantResult.RecordMissing      => ReadDormancyHistoryResult.PlantMissing
        case ReadPlantResult.ReadFailed(reason) => reportDormancyReadFailure(reason)
        case _: ReadPlantResult.Found           =>
          dormancy.listPeriods(plant) match
            case ListDormancyPeriodsResult.Read(periods)      => ReadDormancyHistoryResult.Listed(periods)
            case ListDormancyPeriodsResult.ReadFailed(reason) => reportDormancyReadFailure(reason)

    private def reportDormancyReadFailure(reason: Throwable): ReadDormancyHistoryResult =
      log.error("read dormancy", reason)
      ReadDormancyHistoryResult.ReadFailed(reason)

    override def editDormancy(plant: PlantId, edit: DormancyEdit): EditDormancyResult =
      val dormancyEditResult = lock.exclusively:
        store.read(plant) match
          case ReadPlantResult.RecordMissing                                                             => EditDormancyResult.PlantMissing
          case ReadPlantResult.ReadFailed(reason)                                                        => reportDormancyEditFailure(reason)
          case ReadPlantResult.Found(storedPlant) if storedPlant.details.status === PlantStatus.Archived => EditDormancyResult.PlantArchived
          case ReadPlantResult.Found(storedPlant)                                                        =>
            dormancy.listPeriods(plant) match
              case ListDormancyPeriodsResult.Read(periods)      => changeDormancy(storedPlant, periods, edit)
              case ListDormancyPeriodsResult.ReadFailed(reason) => reportDormancyEditFailure(reason)
      dormancyEditResult.tap:
        case _: EditDormancyResult.Edited =>
          log.info(s"dormancy edited ${plant.value}")
          refreshAttention()
        case _ => ()

    private def reportDormancyEditFailure(reason: Throwable) =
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
            toDormancyEditResult(dormancy.insertPeriod(plant.id, period), periods :+ period)
          else EditDormancyResult.InvalidDates
        case DormancyEdit.End =>
          periods.lastOption.filter(_.maybeEndedAt.isEmpty) match
            case Some(period) => reviseDormancy(plant, periods, NonEmptyList.one(period.copy(maybeEndedAt = today.some)), registered, today)
            case None         => EditDormancyResult.InvalidDates
        case DormancyEdit.CorrectDates(updates) if preservesDormancyStatus(periods, updates) =>
          reviseDormancy(plant, periods, updates, registered, today)
        case _: DormancyEdit.CorrectDates => EditDormancyResult.InvalidDates

    private def preservesDormancyStatus(periods: Vector[DormancyPeriod], updates: NonEmptyList[DormancyPeriod]) =
      val existing = periods.map(period => period.id -> period).toMap
      updates.forall(period => existing.get(period.id).exists(_.maybeEndedAt.isDefined === period.maybeEndedAt.isDefined))

    private def reviseDormancy(
        plant: Plant,
        periods: Vector[DormancyPeriod],
        updates: NonEmptyList[DormancyPeriod],
        registered: LocalDate,
        today: LocalDate
    ) =
      val changes = updates.toList.map(period => period.id -> period).toMap
      val revised = periods.map(period => changes.getOrElse(period.id, period))
      if changes.size === updates.length && hasValidDormancyDates(revised, registered, today) then
        toDormancyEditResult(dormancy.updatePeriods(plant.id, updates), revised)
      else EditDormancyResult.InvalidDates

    private def hasValidDormancyDates(periods: Vector[DormancyPeriod], registeredAt: LocalDate, now: LocalDate) =
      periods.zipWithIndex.forall: (period, index) =>
        val maybeEarliest = if index === 0 then registeredAt.some else periods.lift(index - 1).flatMap(_.maybeEndedAt)
        maybeEarliest.exists(from => !period.startedAt.isBefore(from)) &&
        !period.startedAt.isAfter(now) &&
        period.maybeEndedAt.forall(end => !end.isBefore(period.startedAt) && !end.isAfter(now))

    private def toDormancyEditResult(writeResult: WriteDormancyResult, periods: Vector[DormancyPeriod]) = writeResult match
      case WriteDormancyResult.Written             => EditDormancyResult.Edited(periods)
      case WriteDormancyResult.WriteFailed(reason) => reportDormancyEditFailure(reason)

    private def pairPlantIdWithDisplayName(plant: Plant) =
      plant.id -> plant.details.maybeNickname.map(_.value).getOrElse(plant.details.species.value)

    override def archive(plant: PlantId): ArchivePlantResult =
      val archiveResult = lock.exclusively:
        store.read(plant) match
          case ReadPlantResult.RecordMissing                                                             => ArchivePlantResult.PlantMissing
          case ReadPlantResult.ReadFailed(reason)                                                        => ArchivePlantResult.ArchiveFailed(reason)
          case ReadPlantResult.Found(storedPlant) if storedPlant.details.status === PlantStatus.Archived => ArchivePlantResult.PlantArchived
          case ReadPlantResult.Found(storedPlant)                                                        =>
            val archived = storedPlant.focus(_.details.status).replace(PlantStatus.Archived)
            store.update(archived) match
              case UpdatePlantResult.Updated              => ArchivePlantResult.Archived
              case UpdatePlantResult.PlantMissing         => ArchivePlantResult.PlantMissing
              case UpdatePlantResult.TransitionRejected   => ArchivePlantResult.PlantArchived
              case UpdatePlantResult.UpdateFailed(reason) => ArchivePlantResult.ArchiveFailed(reason)
      archiveResult.tap:
        case ArchivePlantResult.Archived =>
          log.info(s"plant archived ${plant.value}")
          refreshAttention()
        case ArchivePlantResult.ArchiveFailed(reason) => log.error("archive plant", reason)
        case _                                        => ()

    override def edit(plant: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate)
        : EditPlantResult = lock.exclusively:
      val editResult =
        for
          edited <- reviseActivePlantDetails(plant, _.copy(species, maybeNickname, location, substrate))
          _      <- rejectUnavailableComponents(edited.details.substrate)
          saved  <- persistPlantEdit(edited)
        yield saved
      editResult.fold(identity, EditPlantResult.Edited.apply).tap:
        case EditPlantResult.Edited(edited) => log.info(s"plant edited $edited")
        case _                              => ()

    private def reviseActivePlantDetails(plant: PlantId, revise: PlantDetails => PlantDetails): Either[EditPlantResult, Plant] =
      store.read(plant) match
        case ReadPlantResult.RecordMissing      => EditPlantResult.PlantMissing.asLeft
        case ReadPlantResult.ReadFailed(reason) => EditPlantResult.EditFailed(reason).asLeft.tap(_ => log.error("edit plant", reason))
        case ReadPlantResult.Found(storedPlant) if storedPlant.details.status === PlantStatus.Archived => EditPlantResult.PlantArchived.asLeft
        case ReadPlantResult.Found(storedPlant) => storedPlant.focus(_.details).modify(revise).asRight

    private def rejectUnavailableComponents(substrate: Substrate) =
      findUnavailableComponents(substrate) match
        case FindUnavailableComponentsResult.ReadFailed(reason) =>
          EditPlantResult.CatalogReadFailed(reason).asLeft.tap(_ => log.error("edit plant", reason))
        case FindUnavailableComponentsResult.Checked(unavailable) =>
          Either.cond(unavailable.isEmpty, right = (), EditPlantResult.UnknownComponent)

    private def persistPlantEdit(plant: Plant): Either[EditPlantResult, Plant] =
      store.update(plant) match
        case UpdatePlantResult.Updated              => plant.asRight
        case UpdatePlantResult.PlantMissing         => EditPlantResult.PlantMissing.asLeft
        case UpdatePlantResult.TransitionRejected   => EditPlantResult.PlantArchived.asLeft
        case UpdatePlantResult.UpdateFailed(reason) => EditPlantResult.EditFailed(reason).asLeft.tap(_ => log.error("edit plant", reason))
