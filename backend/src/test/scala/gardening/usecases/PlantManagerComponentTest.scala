package gardening.usecases

import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantStore.{GetPlantResult, GetPlantsResult, AddPlantResult, ArchivedCountResult, UpdatePlantResult}
import gardening.ports.SubstrateStore.{GetSubstrateComponentsResult, AddSubstrateComponentResult, GetSubstrateMixesResult, DeleteSubstrateMixResult}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult, GetDormancyHistoryResult, EditDormancyResult}
import gardening.usecases.SubstrateCatalog.{ChangeSubstrateComponentResult, AddSubstrateMixResult, FindUnavailableComponentsResult}
import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.{DormancyStore, PlantStore, PlantManagerMetricsApi}
import gardening.capabilities.{IdGenerator, ExclusiveLock, TestImplicits}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.autoRefine

import language.experimental.captureChecking

import java.time.{Instant, LocalDate}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class PlantManagerComponentTest extends munit.FunSuite with TestImplicits:

  private val perliteId = SubstrateComponentId(buildUuid(3))
  private val lecaId    = SubstrateComponentId(buildUuid(7))

  private val substrate = Substrate
    .of(List(SubstratePart(perliteId, share = 100)))
    .getOrElse(fail("invalid test substrate"))

  private val plantDetails = PlantDetails(
    species = Species("Ficus lyrata"),
    maybeNickname = Nickname("Fern").some,
    location = Location("Balcony"),
    substrate = substrate,
    status = PlantStatus.Active
  )
  private val plant = Plant(id = PlantId(buildUuid(1).toString), details = plantDetails, registeredAt = Instant.EPOCH)

  test("should create an active plant with initial substrate independently of operations"):
    val refs    = Refs()
    val manager = buildManager(refs)

    val result = manager.createPlant(plant.details.species, plant.details.maybeNickname, plant.details.location, substrate)

    val expectedPlant = plant.copy(id = PlantId(buildUuid(1).toString))
    assertEquals(result, CreatePlantResult.Created(expectedPlant))
    assertEquals(refs.createdPlants.get(), Vector(expectedPlant))

  test("should distinguish unknown substrate components, catalog reads, and failed writes"):
    val failure        = RuntimeException("unavailable")
    val missingRefs    = Refs()
    val readFailedRefs = Refs()

    val missing = buildManager(
      missingRefs,
      unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(perliteId))
    ).createPlant(plant.details.species, none, plant.details.location, substrate)
    val readFailed = buildManager(
      readFailedRefs,
      unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(failure)
    ).createPlant(plant.details.species, none, plant.details.location, substrate)
    val writeFailed =
      buildManager(addPlantResult = AddPlantResult.AddFailed(failure)).createPlant(plant.details.species, none, plant.details.location, substrate)

    assertEquals(missing, CreatePlantResult.UnknownComponent)
    assertEquals(readFailed, CreatePlantResult.CatalogReadFailed(failure))
    assertEquals(writeFailed, CreatePlantResult.CreateFailed(failure))
    assertEquals(missingRefs.checkedComponents.get(), Vector(Set(perliteId)))
    assertEquals(missingRefs.createdPlants.get(), Vector.empty)
    assertEquals(readFailedRefs.createdPlants.get(), Vector.empty)

  test("should return current plants by status and surface read failures"):
    val failure = RuntimeException("plant read failed")
    val unnamed = plant.copy(id = PlantId(buildUuid(2).toString), details = plant.details.copy(maybeNickname = None))
    val refs    = Refs()

    val active    = buildManager(refs, getPlantsResult = GetPlantsResult.Read(Vector(plant, unnamed)))
    val failedOne = buildManager(getPlantsResult = GetPlantsResult.ReadFailed(failure))

    val activeResult   = active.getPlants(PlantStatus.Active)
    val archivedResult = failedOne.getPlants(PlantStatus.Archived)

    assertEquals(activeResult, GetPlantsResult.Read(Vector(plant, unnamed)))
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active))
    assertEquals(archivedResult, GetPlantsResult.ReadFailed(failure))

  test("should hydrate display names for active and archived plants at startup"):
    val archived = plant.copy(id = PlantId(buildUuid(9).toString), details = plant.details.copy(status = PlantStatus.Archived, maybeNickname = None))
    val refs     = Refs()
    val maybeArchivedReadResult = GetPlantsResult.Read(Vector(archived)).some
    val manager = buildManager(refs, getPlantsResult = GetPlantsResult.Read(Vector(plant)), maybeArchivedPlantsResult = maybeArchivedReadResult)

    val _ = manager.getPlants(PlantStatus.Active)
    val _ = manager.getPlants(PlantStatus.Archived)

    val expectedDisplayNames = Vector(PlantStatus.Active -> Vector(plant.id -> "Fern"), PlantStatus.Archived -> Vector(archived.id -> "Ficus lyrata"))

    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active, PlantStatus.Archived))
    assertEquals(refs.displayNameWrites.get(), expectedDisplayNames)

  test("should still hydrate active display names when the archived read fails at startup"):
    val refs                    = Refs()
    val maybeArchivedReadResult = GetPlantsResult.ReadFailed(RuntimeException("archived read failed")).some
    val manager = buildManager(refs, getPlantsResult = GetPlantsResult.Read(Vector(plant)), maybeArchivedPlantsResult = maybeArchivedReadResult)

    val _ = manager.getPlants(PlantStatus.Active)
    val _ = manager.getPlants(PlantStatus.Archived)

    assertEquals(refs.displayNameWrites.get(), Vector(PlantStatus.Active -> Vector(plant.id -> "Fern")))

  test("should read a non-negative archived count independently of plant lists"):
    val failure = RuntimeException("count unavailable")
    val refs    = Refs()

    val countResult  = buildManager(refs, archivedCountResult = ArchivedCountResult.Counted(4L)).getArchivedCount
    val failedResult = buildManager(archivedCountResult = ArchivedCountResult.ReadFailed(failure)).getArchivedCount

    assertEquals(countResult, ArchivedCountResult.Counted(4L))
    assertEquals(failedResult, ArchivedCountResult.ReadFailed(failure))
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should archive an active plant without reading the catalog and refresh attention after saving"):
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs          = Refs()

    val result = buildManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(RuntimeException("catalog unavailable")))
      .archivePlant(plant.id)

    assertEquals(result, ArchivePlantResult.Archived)
    assertEquals(refs.checkedComponents.get(), Vector.empty)
    assertEquals(refs.updatedPlants.get(), Vector(archivedPlant))
    assertEquals(refs.attentionRefreshes.get(), Vector(Vector(archivedPlant)))

  test("should not refresh attention when archiving fails"):
    val refs     = Refs()
    val failure  = RuntimeException("store unavailable")
    val archived = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))

    List(
      GetPlantResult.RecordMissing       -> ArchivePlantResult.PlantMissing,
      GetPlantResult.Read(archived)      -> ArchivePlantResult.PlantArchived,
      GetPlantResult.ReadFailed(failure) -> ArchivePlantResult.ArchiveFailed(failure),
      GetPlantResult.Read(plant)         -> ArchivePlantResult.ArchiveFailed(failure)
    ).foreach: (read, expected) =>
      val manager = buildManager(refs, getPlantResult = read, updatePlantResult = UpdatePlantResult.UpdateFailed(failure))
      assertEquals(manager.archivePlant(plant.id), expected)
    assertEquals(refs.updatedPlants.get(), Vector(archived))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should edit an active plant's details independently of operations"):
    val newSubstrate    = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val revisedSpecies  = Species("Monstera deliciosa")
    val revisedLocation = Location("Living room")
    val refs            = Refs()

    val result        = buildManager(refs).editPlant(plant.id, revisedSpecies, none, revisedLocation, newSubstrate)
    val expectedPlant = plant.copy(details = plant.details.copy(revisedSpecies, none, revisedLocation, newSubstrate))

    assertEquals(result, EditPlantResult.Edited(expectedPlant))
    assertEquals(refs.updatedPlants.get(), Vector(expectedPlant))

  test("should preserve missing and rejected store outcomes during plant writes"):
    val details  = plant.details
    val missing  = buildManager(Refs(), updatePlantResult = UpdatePlantResult.PlantMissing)
    val rejected = buildManager(Refs(), updatePlantResult = UpdatePlantResult.TransitionRejected)

    val missingEdit     = missing.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val rejectedEdit    = rejected.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val missingArchive  = missing.archivePlant(plant.id)
    val rejectedArchive = rejected.archivePlant(plant.id)

    assertEquals(missingArchive, ArchivePlantResult.PlantMissing)
    assertEquals(rejectedArchive, ArchivePlantResult.PlantArchived)
    assertEquals(missingEdit, EditPlantResult.PlantMissing)
    assertEquals(rejectedEdit, EditPlantResult.PlantArchived)

  test("should reject editing an archived plant regardless of the requested change, and preserve distinct failure results"):
    val failure       = RuntimeException("write unavailable")
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val readFailure   = RuntimeException("read unavailable")
    val refs          = Refs()

    val details                            = plant.details.copy(location = Location("Kitchen"))
    val archivedWithUnknownComponentResult = buildManager(
      refs,
      getPlantResult = GetPlantResult.Read(archivedPlant),
      unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(perliteId))
    ).editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val missingResult = buildManager(refs, getPlantResult = GetPlantResult.RecordMissing)
      .editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val readResult = buildManager(refs, getPlantResult = GetPlantResult.ReadFailed(readFailure))
      .editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val writeFailedResult = buildManager(refs, updatePlantResult = UpdatePlantResult.UpdateFailed(failure))
      .editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(archivedWithUnknownComponentResult, EditPlantResult.PlantArchived)
    assertEquals(missingResult, EditPlantResult.PlantMissing)
    assertEquals(readResult, EditPlantResult.EditFailed(readFailure))
    assertEquals(writeFailedResult, EditPlantResult.EditFailed(failure))
    val attemptedWrite = plant.copy(details = plant.details.copy(location = Location("Kitchen")))
    assertEquals(refs.updatedPlants.get(), Vector(attemptedWrite))

  test("should distinguish unknown substrate components and catalog read failures when changing substrate"):
    val newSubstrate = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val failure      = RuntimeException("unavailable")
    val refs         = Refs()

    val unknownResult = buildManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(lecaId)))
      .editPlant(plant.id, plant.details.species, plant.details.maybeNickname, plant.details.location, newSubstrate)
    val readFailedResult = buildManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(failure))
      .editPlant(plant.id, plant.details.species, plant.details.maybeNickname, plant.details.location, newSubstrate)

    assertEquals(unknownResult, EditPlantResult.UnknownComponent)
    assertEquals(readFailedResult, EditPlantResult.CatalogReadFailed(failure))
    assertEquals(refs.checkedComponents.get(), Vector(Set(lecaId), Set(lecaId)))
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should reject starting dormancy for an archived plant without refreshing attention"):
    val refs     = Refs()
    val archived = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val manager  = buildManager(refs, getPlantResult = GetPlantResult.Read(archived), now = plant.registeredAt.plusSeconds(86410))

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.PlantArchived)
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), start, start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val refs      = Refs()
    val manager   =
      buildManager(refs, now = plant.registeredAt.plusSeconds(86410), dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(original)))

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(NonEmptyList.one(corrected)))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(corrected)))

  private val today      = LocalDate.of(1970, 1, 1)
  private val openPeriod = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), today, maybeEndedAt = None)

  test("should return an empty dormancy history for a plant without periods"):
    val manager = buildManager()

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.Read(Vector.empty))

  test("should reject ending dormancy without an open period"):
    val manager = buildManager()

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.End), EditDormancyResult.InvalidDates)

  test("should reject starting dormancy while a period is open"):
    val manager = buildManager(dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(openPeriod)))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.InvalidDates)

  List(
    "before registration" -> openPeriod.copy(startedAt = today.minusDays(1)),
    "in the future"       -> openPeriod.copy(startedAt = today.plusDays(1)),
    "for an unknown ID"   -> openPeriod.copy(id = DormancyPeriodId(buildUuid(2).toString))
  ).foreach: (name, correction) =>
    test(s"should reject a dormancy correction $name"):
      val manager = buildManager(dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(openPeriod)))

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(NonEmptyList.one(correction)))

      assertEquals(result, EditDormancyResult.InvalidDates)

  test("should report a missing plant when reading dormancy history"):
    val manager = buildManager(getPlantResult = GetPlantResult.RecordMissing)

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.PlantMissing)

  test("should report a missing plant when editing dormancy"):
    val manager = buildManager(getPlantResult = GetPlantResult.RecordMissing)

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.PlantMissing)

  test("should report a failed plant read when reading dormancy history"):
    val offline = RuntimeException("plant store offline")
    val manager = buildManager(getPlantResult = GetPlantResult.ReadFailed(offline))

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.ReadFailed(offline))

  test("should report a failed plant read when editing dormancy"):
    val offline = RuntimeException("plant store offline")
    val manager = buildManager(getPlantResult = GetPlantResult.ReadFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should start dormancy on the day the previous period ended"):
    val end     = today.plusDays(1)
    val first   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), today, end.some)
    val refs    = Refs()
    val manager = buildManager(refs, now = plant.registeredAt.plusSeconds(86400), dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(first)))

    val started = manager.editDormancy(plant.id, DormancyEdit.Start)

    val opened = openPeriod.copy(startedAt = end)
    assertEquals(started, EditDormancyResult.Edited(Vector(first, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.attentionRefreshes.get().size, 1)

  test("should end dormancy on the day it started"):
    val nextDay  = today.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), today, nextDay.some)
    val current  = openPeriod.copy(startedAt = nextDay)
    val refs     = Refs()
    val manager  = buildManager(
      refs,
      now = plant.registeredAt.plusSeconds(86400),
      dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(previous, current))
    )

    val ended = manager.editDormancy(plant.id, DormancyEdit.End)

    val closed = current.copy(maybeEndedAt = nextDay.some)
    assertEquals(ended, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))

  test("should report a failed dormancy read when reading the history"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildManager(dormancyReadResult = ListDormancyPeriodsResult.ReadFailed(offline))

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.ReadFailed(offline))

  test("should report a failed dormancy read when editing periods"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildManager(dormancyReadResult = ListDormancyPeriodsResult.ReadFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should report a failed insert when starting dormancy"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildManager(dormancyWriteResult = WriteDormancyResult.WriteFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should not refresh attention after failing to save a dormancy correction"):
    val refs    = Refs()
    val day     = DormancyDay.fromInstant(plant.registeredAt)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), day, maybeEndedAt = None)
    val offline = RuntimeException("dormancy store offline")
    val broken  =
      buildManager(
        refs,
        dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(period)),
        dormancyWriteResult = WriteDormancyResult.WriteFailed(offline)
      )

    val failed = broken.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(failed, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should refresh attention after releasing the plant lock for dormancy edits and archives"):
    val refs                   = Refs()
    val refreshCountsAtRelease = AtomicReference(Vector.empty[Int])
    val lock                   = new ExclusiveLock:
      override def exclusively[A](operation: => A): A =
        try operation
        finally
          val _ = refreshCountsAtRelease.updateAndGet(_ :+ refs.attentionRefreshes.get().size)
    val manager = buildManager(refs, lock = lock)

    val edited   = manager.editDormancy(plant.id, DormancyEdit.Start)
    val archived = manager.archivePlant(plant.id)

    val period = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), DormancyDay.fromInstant(plant.registeredAt), maybeEndedAt = None)
    assertEquals(edited, EditDormancyResult.Edited(Vector(period)))
    assertEquals(archived, ArchivePlantResult.Archived)
    assertEquals(refreshCountsAtRelease.get(), Vector(0, 1))
    assertEquals(refs.attentionRefreshes.get().size, 2)

  final private case class Refs():
    val createdPlants: AtomicReference[Vector[Plant]]                                        = AtomicReference(Vector.empty)
    val requestedStatuses: AtomicReference[Vector[PlantStatus]]                              = AtomicReference(Vector.empty)
    val updatedPlants: AtomicReference[Vector[Plant]]                                        = AtomicReference(Vector.empty)
    val periodInserts: AtomicReference[Vector[(PlantId, DormancyPeriod)]]                    = AtomicReference(Vector.empty)
    val periodUpdates: AtomicReference[Vector[(PlantId, NonEmptyList[DormancyPeriod])]]      = AtomicReference(Vector.empty)
    val attentionRefreshes: AtomicReference[Vector[Vector[Plant]]]                           = AtomicReference(Vector.empty)
    val displayNameWrites: AtomicReference[Vector[(PlantStatus, Vector[(PlantId, String)])]] = AtomicReference(Vector.empty)
    val checkedComponents: AtomicReference[Vector[Set[SubstrateComponentId]]]                = AtomicReference(Vector.empty)

  private def buildRecordingMetrics(refs: Refs): PlantManagerMetricsApi = new PlantManagerMetricsApi:
    def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
    def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
    def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit =
      refs.displayNameWrites.updateAndGet(_ :+ (status -> plants)): Unit

  private def buildManager(
      refs: Refs = Refs(),
      addPlantResult: AddPlantResult = AddPlantResult.Added,
      getPlantsResult: GetPlantsResult = GetPlantsResult.Read(Vector.empty),
      maybeArchivedPlantsResult: Option[GetPlantsResult] = None,
      archivedCountResult: ArchivedCountResult = ArchivedCountResult.Counted(0L),
      getPlantResult: GetPlantResult = GetPlantResult.Read(plant),
      updatePlantResult: UpdatePlantResult = UpdatePlantResult.Updated,
      unavailableComponentsResult: FindUnavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set.empty),
      now: Instant = plant.registeredAt,
      dormancyReadResult: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty),
      dormancyWriteResult: WriteDormancyResult = WriteDormancyResult.Written,
      lock: ExclusiveLock = ExclusiveLock.make()
  ) =
    val store = new PlantStore:
      override def addPlant(plant: Plant): AddPlantResult =
        refs.createdPlants.updateAndGet(_ :+ plant).pipe(_ => addPlantResult)
      override def getPlants(status: PlantStatus): GetPlantsResult =
        refs.requestedStatuses.updateAndGet(_ :+ status)
        status match
          case PlantStatus.Archived => maybeArchivedPlantsResult.getOrElse(getPlantsResult)
          case _                    => getPlantsResult
      override def getArchivedCount: ArchivedCountResult        = archivedCountResult
      override def getPlant(plant: PlantId): GetPlantResult     = getPlantResult
      override def updatePlant(plant: Plant): UpdatePlantResult =
        refs.updatedPlants.updateAndGet(_ :+ plant).pipe(_ => updatePlantResult)
    val substrateCatalog = new SubstrateCatalog:
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        refs.checkedComponents.updateAndGet(_ :+ selected).pipe(_ => unavailableComponentsResult)
      override def getSubstrateComponents: GetSubstrateComponentsResult =
        fail("plants must not list substrate components")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        fail("plants must not write substrate components")
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("plants must not edit substrate components")
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        fail("plants must not archive substrate components")
      override def getSubstrateMixes: GetSubstrateMixesResult =
        fail("plants must not read substrate mixes")
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("plants must not write substrate mixes")
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        fail("plants must not delete substrate mixes")
    val dormancy = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult =
        dormancyReadResult
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
        refs.periodInserts.updateAndGet(_ :+ (plant -> period)).pipe(_ => dormancyWriteResult)
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
        refs.periodUpdates.updateAndGet(_ :+ (plant -> updates)).pipe(_ => dormancyWriteResult)
    val refresh = () =>
      val _ = refs.attentionRefreshes.updateAndGet(_ :+ refs.updatedPlants.get())
    PlantManager.make(using store, dormancy, substrateCatalog, () => buildUuid(1), () => now, lock, refresh)(
      using
      log,
      buildRecordingMetrics(refs)
    )
