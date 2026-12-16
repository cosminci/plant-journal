package gardening.usecases

import cats.syntax.either.*
import cats.syntax.eq.*
import gardening.capabilities.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PlantStore.*
import gardening.ports.{PlantManagerMetricsApi, PlantStore}
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult
import monocle.syntax.all.*

import scala.util.chaining.scalaUtilChainingOps

import PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult}
import language.experimental.captureChecking

trait PlantManager:
  def create(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult
  def list(status: PlantStatus): ListPlantsResult
  def countArchived: CountArchivedPlantsResult
  def edit(plant: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): EditPlantResult
  def archive(plant: PlantId): ArchivePlantResult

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

  def make(using
      store: PlantStore^,
      substrateCatalog: SubstrateCatalog^,
      ids: IdGenerator^,
      clock: Clock^,
      lock: ExclusiveLock^,
      refreshAttention: () => Unit
  )(using
      log: Logger^,
      metrics: PlantManagerMetricsApi^
  ): PlantManager^{store, substrateCatalog, ids, clock, lock, refreshAttention, log, metrics} =
    new LivePlantManager

  final private class LivePlantManager(using
      store: PlantStore^,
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
