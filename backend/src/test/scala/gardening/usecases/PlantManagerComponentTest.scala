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

  test("should create an active plant with initial substrate independently of operations"):
    val componentId = SubstrateComponentId(buildUuid(3))
    val substrate   = Substrate
      .of(List(SubstratePart(componentId, share = 100)))
      .getOrElse(fail("invalid test substrate"))
    val details = PlantDetails(
      species = Species("Ficus lyrata"),
      maybeNickname = Nickname("Fern").some,
      location = Location("Balcony"),
      substrate = substrate,
      status = PlantStatus.Active
    )
    val registeredAt  = Instant.EPOCH
    val expectedPlant = Plant(id = PlantId(buildUuid(1).toString), details = details, registeredAt = registeredAt)
    val refs          = Refs()
    val manager       = buildPlantManager(refs, now = registeredAt)

    val result = manager.createPlant(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(result, CreatePlantResult.Created(expectedPlant))
    assertEquals(refs.createdPlants.get(), Vector(expectedPlant))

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

  test("should return active plants"):
    val unnamed = plant.copy(id = PlantId(buildUuid(2).toString), details = plant.details.copy(maybeNickname = None))
    val refs    = Refs()
    val manager = buildPlantManager(refs, activePlantsResult = GetPlantsResult.Read(Vector(plant, unnamed)))

    val result = manager.getPlants(PlantStatus.Active)

    assertEquals(result, GetPlantsResult.Read(Vector(plant, unnamed)))
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active))

  test("should publish display names when listing active and archived plants"):
    val archivedPlant =
      plant.copy(id = PlantId(buildUuid(9).toString), details = plant.details.copy(status = PlantStatus.Archived, maybeNickname = None))
    val refs    = Refs()
    val manager =
      buildPlantManager(
        refs,
        activePlantsResult = GetPlantsResult.Read(Vector(plant)),
        archivedPlantsResult = GetPlantsResult.Read(Vector(archivedPlant))
      )

    val _ = manager.getPlants(PlantStatus.Active)
    val _ = manager.getPlants(PlantStatus.Archived)

    val expectedDisplayNames =
      Vector(PlantStatus.Active -> Vector(plant.id -> "Fern"), PlantStatus.Archived -> Vector(archivedPlant.id -> "Ficus lyrata"))

    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active, PlantStatus.Archived))
    assertEquals(refs.displayNameWrites.get(), expectedDisplayNames)

  test("should read the archived count independently of plant lists"):
    val refs = Refs()

    val countResult = buildPlantManager(refs, archivedCountResult = ArchivedCountResult.Counted(4L)).getArchivedCount

    assertEquals(countResult, ArchivedCountResult.Counted(4L))
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should archive an active plant without reading the catalog and refresh attention after saving"):
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs          = Refs()

    val result =
      buildPlantManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(RuntimeException("catalog unavailable")))
        .archivePlant(plant.id)

    assertEquals(result, ArchivePlantResult.Archived)
    assertEquals(refs.checkedComponents.get(), Vector.empty)
    assertEquals(refs.updatedPlants.get(), Vector(archivedPlant))
    assertEquals(refs.attentionRefreshes.get(), Vector(Vector(archivedPlant)))

  test("should edit an active plant's details independently of operations"):
    val newSubstrate    = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val revisedSpecies  = Species("Monstera deliciosa")
    val revisedLocation = Location("Living room")
    val refs            = Refs()

    val result        = buildPlantManager(refs).editPlant(plant.id, revisedSpecies, none, revisedLocation, newSubstrate)
    val expectedPlant = plant.copy(details = plant.details.copy(revisedSpecies, none, revisedLocation, newSubstrate))

    assertEquals(result, EditPlantResult.Edited(expectedPlant))
    assertEquals(refs.updatedPlants.get(), Vector(expectedPlant))

  private val today      = LocalDate.of(1970, 1, 1)
  private val openPeriod = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), today, maybeEndedAt = None)

  test("should return an empty dormancy history for a plant without periods"):
    val manager = buildPlantManager()

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.Read(Vector.empty))

  test("should start dormancy on the day the previous period ended"):
    val end     = today.plusDays(1)
    val first   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), today, end.some)
    val refs    = Refs()
    val manager =
      buildPlantManager(refs, now = plant.registeredAt.plusSeconds(86400), dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(first)))

    val startResult = manager.editDormancy(plant.id, DormancyEdit.Start)

    val opened = openPeriod.copy(startedAt = end)
    assertEquals(startResult, EditDormancyResult.Edited(Vector(first, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.attentionRefreshes.get().size, 1)

  test("should end dormancy on the day it started"):
    val nextDay  = today.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), today, nextDay.some)
    val current  = openPeriod.copy(startedAt = nextDay)
    val refs     = Refs()
    val manager  = buildPlantManager(
      refs,
      now = plant.registeredAt.plusSeconds(86400),
      dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(previous, current))
    )

    val endResult = manager.editDormancy(plant.id, DormancyEdit.End)

    val closed = current.copy(maybeEndedAt = nextDay.some)
    assertEquals(endResult, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), start, start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val refs      = Refs()
    val manager   =
      buildPlantManager(refs, now = plant.registeredAt.plusSeconds(86410), dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(original)))

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(NonEmptyList.one(corrected)))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(corrected)))

  test("should report a failure to read archived plants"):
    val failure = RuntimeException("plant read failed")
    val manager = buildPlantManager(archivedPlantsResult = GetPlantsResult.ReadFailed(failure))

    assertEquals(manager.getPlants(PlantStatus.Archived), GetPlantsResult.ReadFailed(failure))

  test("should retain active display names when the archived read fails"):
    val refs    = Refs()
    val manager = buildPlantManager(
      refs,
      activePlantsResult = GetPlantsResult.Read(Vector(plant)),
      archivedPlantsResult = GetPlantsResult.ReadFailed(RuntimeException("archived read failed"))
    )

    val _ = manager.getPlants(PlantStatus.Active)
    val _ = manager.getPlants(PlantStatus.Archived)

    assertEquals(refs.displayNameWrites.get(), Vector(PlantStatus.Active -> Vector(plant.id -> "Fern")))

  test("should report a failure to read the archived count"):
    val failure = RuntimeException("count unavailable")
    val manager = buildPlantManager(archivedCountResult = ArchivedCountResult.ReadFailed(failure))

    assertEquals(manager.getArchivedCount, ArchivedCountResult.ReadFailed(failure))

  test("should reject creation when a substrate component is unavailable"):
    val refs    = Refs()
    val manager = buildPlantManager(
      refs,
      unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(perliteId))
    )

    val result = manager.createPlant(plant.details.species, none, plant.details.location, substrate)

    assertEquals(result, CreatePlantResult.UnknownComponent)
    assertEquals(refs.checkedComponents.get(), Vector(Set(perliteId)))
    assertEquals(refs.createdPlants.get(), Vector.empty)

  test("should report a catalog read failure without creating a plant"):
    val failure = RuntimeException("unavailable")
    val refs    = Refs()
    val manager = buildPlantManager(
      refs,
      unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(failure)
    )

    val result = manager.createPlant(plant.details.species, none, plant.details.location, substrate)

    assertEquals(result, CreatePlantResult.CatalogReadFailed(failure))
    assertEquals(refs.createdPlants.get(), Vector.empty)

  test("should report a failed plant creation write"):
    val failure = RuntimeException("unavailable")
    val manager = buildPlantManager(addPlantResult = AddPlantResult.AddFailed(failure))

    val result = manager.createPlant(plant.details.species, none, plant.details.location, substrate)

    assertEquals(result, CreatePlantResult.CreateFailed(failure))

  test("should not refresh attention when archiving fails"):
    val refs          = Refs()
    val failure       = RuntimeException("store unavailable")
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))

    case class ArchiveCase(read: GetPlantResult, expected: ArchivePlantResult)
    List(
      ArchiveCase(read = GetPlantResult.RecordMissing, expected = ArchivePlantResult.PlantMissing),
      ArchiveCase(read = GetPlantResult.Read(archivedPlant), expected = ArchivePlantResult.PlantArchived),
      ArchiveCase(read = GetPlantResult.ReadFailed(failure), expected = ArchivePlantResult.ArchiveFailed(failure)),
      ArchiveCase(read = GetPlantResult.Read(plant), expected = ArchivePlantResult.ArchiveFailed(failure))
    ).foreach: scenario =>
      val manager = buildPlantManager(refs, getPlantResult = scenario.read, updatePlantResult = UpdatePlantResult.UpdateFailed(failure))
      assertEquals(manager.archivePlant(plant.id), scenario.expected)
    assertEquals(refs.updatedPlants.get(), Vector(archivedPlant))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a plant that disappeared before an edit or archive write"):
    val details = plant.details
    val manager = buildPlantManager(updatePlantResult = UpdatePlantResult.PlantMissing)

    val editResult    = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val archiveResult = manager.archivePlant(plant.id)

    assertEquals(editResult, EditPlantResult.PlantMissing)
    assertEquals(archiveResult, ArchivePlantResult.PlantMissing)

  test("should report a rejected edit or archive transition as an archived plant"):
    val details = plant.details
    val manager = buildPlantManager(updatePlantResult = UpdatePlantResult.TransitionRejected)

    val editResult    = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
    val archiveResult = manager.archivePlant(plant.id)

    assertEquals(editResult, EditPlantResult.PlantArchived)
    assertEquals(archiveResult, ArchivePlantResult.PlantArchived)

  test("should reject editing an archived plant"):
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs          = Refs()
    val details       = plant.details.copy(location = Location("Kitchen"))
    val manager       = buildPlantManager(
      refs,
      getPlantResult = GetPlantResult.Read(archivedPlant),
      unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(perliteId))
    )

    val result = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(result, EditPlantResult.PlantArchived)
    assertEquals(refs.checkedComponents.get(), Vector.empty)
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should reject an archived plant before checking a changed substrate"):
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val newSubstrate  = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val refs          = Refs()
    val manager       = buildPlantManager(
      refs,
      getPlantResult = GetPlantResult.Read(archivedPlant),
      unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(lecaId))
    )

    val result = manager.editPlant(plant.id, plant.details.species, plant.details.maybeNickname, plant.details.location, newSubstrate)

    assertEquals(result, EditPlantResult.PlantArchived)
    assertEquals(refs.checkedComponents.get(), Vector.empty)
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a missing plant when editing"):
    val refs    = Refs()
    val details = plant.details.copy(location = Location("Kitchen"))
    val manager = buildPlantManager(refs, getPlantResult = GetPlantResult.RecordMissing)

    val result = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(result, EditPlantResult.PlantMissing)
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a plant read failure when editing"):
    val failure = RuntimeException("read unavailable")
    val refs    = Refs()
    val details = plant.details.copy(location = Location("Kitchen"))
    val manager = buildPlantManager(refs, getPlantResult = GetPlantResult.ReadFailed(failure))

    val result = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(result, EditPlantResult.EditFailed(failure))
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a plant write failure when editing"):
    val failure = RuntimeException("write unavailable")
    val refs    = Refs()
    val details = plant.details.copy(location = Location("Kitchen"))
    val manager = buildPlantManager(refs, updatePlantResult = UpdatePlantResult.UpdateFailed(failure))

    val result = manager.editPlant(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(result, EditPlantResult.EditFailed(failure))
    assertEquals(refs.updatedPlants.get(), Vector(plant.copy(details = details)))

  test("should reject a change to an unavailable substrate component"):
    val newSubstrate = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val refs         = Refs()
    val manager      = buildPlantManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set(lecaId)))

    val result = manager.editPlant(plant.id, plant.details.species, plant.details.maybeNickname, plant.details.location, newSubstrate)

    assertEquals(result, EditPlantResult.UnknownComponent)
    assertEquals(refs.checkedComponents.get(), Vector(Set(lecaId)))
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a catalog read failure when changing substrate"):
    val newSubstrate = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid test substrate"))
    val failure      = RuntimeException("unavailable")
    val refs         = Refs()
    val manager      = buildPlantManager(refs, unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(failure))

    val result = manager.editPlant(plant.id, plant.details.species, plant.details.maybeNickname, plant.details.location, newSubstrate)

    assertEquals(result, EditPlantResult.CatalogReadFailed(failure))
    assertEquals(refs.checkedComponents.get(), Vector(Set(lecaId)))
    assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should reject starting dormancy for an archived plant without refreshing attention"):
    val refs          = Refs()
    val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val manager       = buildPlantManager(refs, getPlantResult = GetPlantResult.Read(archivedPlant), now = plant.registeredAt.plusSeconds(86410))

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.PlantArchived)
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should reject ending dormancy without an open period"):
    val manager = buildPlantManager()

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.End), EditDormancyResult.InvalidDates)

  test("should reject starting dormancy while a period is open"):
    val manager = buildPlantManager(dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(openPeriod)))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.InvalidDates)

  private case class CorrectionCase(name: String, period: DormancyPeriod)
  List(
    CorrectionCase(name = "before registration", period = openPeriod.copy(startedAt = today.minusDays(1))),
    CorrectionCase(name = "in the future", period = openPeriod.copy(startedAt = today.plusDays(1))),
    CorrectionCase(name = "for an unknown ID", period = openPeriod.copy(id = DormancyPeriodId(buildUuid(2).toString)))
  ).foreach: scenario =>
    test(s"should reject a dormancy correction ${scenario.name}"):
      val manager = buildPlantManager(dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(openPeriod)))

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(NonEmptyList.one(scenario.period)))

      assertEquals(result, EditDormancyResult.InvalidDates)

  test("should report a missing plant when reading dormancy history"):
    val manager = buildPlantManager(getPlantResult = GetPlantResult.RecordMissing)

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.PlantMissing)

  test("should report a missing plant when editing dormancy"):
    val manager = buildPlantManager(getPlantResult = GetPlantResult.RecordMissing)

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.PlantMissing)

  test("should report a failed plant read when reading dormancy history"):
    val offline = RuntimeException("plant store offline")
    val manager = buildPlantManager(getPlantResult = GetPlantResult.ReadFailed(offline))

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.ReadFailed(offline))

  test("should report a failed plant read when editing dormancy"):
    val offline = RuntimeException("plant store offline")
    val manager = buildPlantManager(getPlantResult = GetPlantResult.ReadFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should report a failed dormancy read when reading the history"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildPlantManager(dormancyReadResult = ListDormancyPeriodsResult.ReadFailed(offline))

    assertEquals(manager.getDormancyHistory(plant.id), GetDormancyHistoryResult.ReadFailed(offline))

  test("should report a failed dormancy read when editing periods"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildPlantManager(dormancyReadResult = ListDormancyPeriodsResult.ReadFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should report a failed insert when starting dormancy"):
    val offline = RuntimeException("dormancy store offline")
    val manager = buildPlantManager(dormancyWriteResult = WriteDormancyResult.WriteFailed(offline))

    assertEquals(manager.editDormancy(plant.id, DormancyEdit.Start), EditDormancyResult.EditFailed(offline))

  test("should not refresh attention after failing to end dormancy"):
    val refs    = Refs()
    val day     = DormancyDay.fromInstant(plant.registeredAt)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), day, maybeEndedAt = None)
    val offline = RuntimeException("dormancy store offline")
    val broken  =
      buildPlantManager(
        refs,
        dormancyReadResult = ListDormancyPeriodsResult.Read(Vector(period)),
        dormancyWriteResult = WriteDormancyResult.WriteFailed(offline)
      )

    val editResult = broken.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should refresh attention after releasing the plant lock for dormancy edits and archives"):
    val refs                   = Refs()
    val refreshCountsAtRelease = AtomicReference(Vector.empty[Int])
    val lock                   = new ExclusiveLock:
      override def exclusively[A](operation: => A): A =
        try operation
        finally
          val _ = refreshCountsAtRelease.updateAndGet(_ :+ refs.attentionRefreshes.get().size)
    val manager = buildPlantManager(refs, lock = lock)

    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)
    val archiveResult = manager.archivePlant(plant.id)

    val period = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), DormancyDay.fromInstant(plant.registeredAt), maybeEndedAt = None)
    assertEquals(editResult, EditDormancyResult.Edited(Vector(period)))
    assertEquals(archiveResult, ArchivePlantResult.Archived)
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

  private def buildPlantManager(
      refs: Refs = Refs(),
      addPlantResult: AddPlantResult = AddPlantResult.Added,
      activePlantsResult: GetPlantsResult = GetPlantsResult.Read(Vector.empty),
      archivedPlantsResult: GetPlantsResult = GetPlantsResult.Read(Vector.empty),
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
          case PlantStatus.Active   => activePlantsResult
          case PlantStatus.Archived => archivedPlantsResult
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
    val metrics = new PlantManagerMetricsApi:
      def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
      def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit =
        refs.displayNameWrites.updateAndGet(_ :+ (status -> plants)): Unit
    PlantManager.make(using store, dormancy, substrateCatalog, () => buildUuid(1), () => now, lock, refresh)(
      using
      log,
      metrics
    )
