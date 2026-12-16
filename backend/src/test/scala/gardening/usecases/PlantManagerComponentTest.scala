package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.capabilities.ExclusiveLock
import gardening.capabilities.TestImplicits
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
import gardening.ports.SubstrateStore.AddSubstrateComponentResult
import gardening.ports.SubstrateStore.DeleteSubstrateMixResult
import gardening.ports.SubstrateStore.GetSubstrateComponentsResult
import gardening.ports.SubstrateStore.GetSubstrateMixesResult
import gardening.usecases.PlantManager.ArchivePlantResult
import gardening.usecases.PlantManager.CreatePlantResult
import gardening.usecases.PlantManager.EditDormancyResult
import gardening.usecases.PlantManager.EditPlantResult
import gardening.usecases.PlantManager.ReadDormancyHistoryResult
import gardening.usecases.SubstrateCatalog.AddSubstrateMixResult
import gardening.usecases.SubstrateCatalog.ChangeSubstrateComponentResult
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult
import io.github.iltotore.iron.*
import io.github.iltotore.iron.autoRefine

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import scala.language.experimental.captureChecking
import scala.util.chaining.scalaUtilChainingOps

class PlantManagerComponentTest extends munit.FunSuite with TestImplicits:

  test("should register an active plant with its initial substrate"):
    val perlite      = SubstrateComponentId(buildUuid(3))
    val substrate    = Substrate.of(List(SubstratePart(perlite, share = 100))).getOrElse(fail("invalid test substrate"))
    val details      = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active)
    val registeredAt = Instant.EPOCH
    val id           = buildUuid(1)
    val expected     = Plant(PlantId(id.toString), details, registeredAt)
    val refs         = Refs()
    val manager      = buildPlantManager(refs)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(createResult, CreatePlantResult.Created(expected))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val perlite          = SubstrateComponentId(buildUuid(3))
  private val initialSubstrate = Substrate.of(List(SubstratePart(perlite, share = 100))).getOrElse(fail("invalid test substrate"))
  private val initialDetails = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), initialSubstrate, PlantStatus.Active)
  private val plant          = Plant(PlantId(buildUuid(1).toString), initialDetails, registeredAt = Instant.EPOCH)

  test("should replace an active plant's details and validate its new substrate"):
    val leca      = SubstrateComponentId(buildUuid(7))
    val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
    val species   = Species("Monstera deliciosa")
    val location  = Location("Living room")
    val expected  = plant.copy(details = plant.details.copy(species, maybeNickname = None, location, substrate))
    val refs      = Refs()
    val manager   = buildPlantManager(refs)

    val editResult = manager.edit(plant.id, species, maybeNickname = None, location, substrate)

    assertEquals(editResult, EditPlantResult.Edited(expected))
    assertEquals(refs.updatedPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should archive an active plant even if its substrate is unavailable and refresh attention after saving"):
    val archived = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, componentCheck = FindUnavailableComponentsResult.Checked(Set(perlite)))

    val archiveResult = manager.archive(plant.id)

    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(refs.updatedPlants.get(), Vector(archived))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should list active and archived plants"):
    val otherActive      = plant.copy(id = PlantId(buildUuid(2).toString))
    val archived         = plant.copy(id = PlantId(buildUuid(9).toString), details = plant.details.copy(status = PlantStatus.Archived))
    val activePlants     = Vector(plant, otherActive)
    val archivedPlants   = Vector(archived)
    val plantListResults = Map(
      PlantStatus.Active   -> ListPlantsResult.Listed(activePlants),
      PlantStatus.Archived -> ListPlantsResult.Listed(archivedPlants)
    )
    val manager = buildPlantManager(plantListResults = plantListResults)

    val activePlantsResult   = manager.list(PlantStatus.Active)
    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(activePlantsResult, ListPlantsResult.Listed(activePlants))
    assertEquals(archivedPlantsResult, ListPlantsResult.Listed(archivedPlants))

  test("should report a failed archived plant read"):
    val failure          = RuntimeException("archived read failed")
    val plantListResults = Map(PlantStatus.Archived -> ListPlantsResult.ReadFailed(failure))
    val manager          = buildPlantManager(plantListResults = plantListResults)

    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(archivedPlantsResult, ListPlantsResult.ReadFailed(failure))

  private val countFailure = RuntimeException("count unavailable")
  List(CountArchivedPlantsResult.Counted(4L), CountArchivedPlantsResult.ReadFailed(countFailure)).foreach: expected =>
    test(s"should return $expected from the archived count independently of plant lists"):
      val manager = buildPlantManager(countArchivedResult = expected)

      val countArchivedResult = manager.countArchived

      assertEquals(countArchivedResult, expected)

  test("should read an empty dormancy history for a plant without periods"):
    val manager = buildPlantManager()

    val historyResult = manager.readDormancyHistory(plant.id)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector.empty))

  test("should start dormancy on the day the previous period ended"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val nextId   = buildUuid(3)
    val opened   = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = end, maybeEndedAt = None)
    val now      = DormancyDay.toMidnightInstant(end)
    val history  = ListDormancyPeriodsResult.Read(Vector(previous))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, now = now, historyRead = history, nextId = nextId)

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should end dormancy on the day it started"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val current  = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = end, maybeEndedAt = None)
    val closed   = current.copy(maybeEndedAt = end.some)
    val now      = DormancyDay.toMidnightInstant(end)
    val history  = ListDormancyPeriodsResult.Read(Vector(previous, current))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, now = now, historyRead = history)

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val updates   = NonEmptyList.one(corrected)
    val now       = DormancyDay.toMidnightInstant(start)
    val history   = ListDormancyPeriodsResult.Read(Vector(original))
    val refs      = Refs()
    val manager   = buildPlantManager(refs, now = now, historyRead = history)

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(updates))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  final private case class CatalogCheckCase(check: FindUnavailableComponentsResult, registration: CreatePlantResult, edit: EditPlantResult)
  private val leca           = SubstrateComponentId(buildUuid(7))
  private val catalogOffline = RuntimeException("catalog unavailable")
  private val unavailable    =
    CatalogCheckCase(FindUnavailableComponentsResult.Checked(Set(leca)), CreatePlantResult.UnknownComponent, EditPlantResult.UnknownComponent)
  private val unreadableCatalog = CatalogCheckCase(
    FindUnavailableComponentsResult.ReadFailed(catalogOffline),
    CreatePlantResult.CatalogReadFailed(catalogOffline),
    EditPlantResult.CatalogReadFailed(catalogOffline)
  )
  List(unavailable, unreadableCatalog).foreach: scenario =>
    test(s"should return ${scenario.registration} and ${scenario.edit} without writing a plant"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val refs      = Refs()
      val manager   = buildPlantManager(refs, componentCheck = scenario.check)

      val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)
      val editResult   = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(createResult, scenario.registration)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.createdPlants.get(), Vector.empty)
      assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a failed registration write"):
    val failure  = RuntimeException("plant store unavailable")
    val details  = plant.details
    val now      = Instant.EPOCH
    val nextId   = buildUuid(2)
    val expected = Plant(PlantId(nextId.toString), details, now)
    val refs     = Refs()
    val manager  = buildPlantManager(refs, addResult = AddPlantResult.AddFailed(failure), nextId = nextId)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(createResult, CreatePlantResult.CreateFailed(failure))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class PlantReadCase(plantReadResult: ReadPlantResult, edit: EditPlantResult, archive: ArchivePlantResult)
  private val plantOffline  = RuntimeException("plant store unavailable")
  private val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
  List(
    PlantReadCase(ReadPlantResult.RecordMissing, EditPlantResult.PlantMissing, ArchivePlantResult.PlantMissing),
    PlantReadCase(ReadPlantResult.Found(archivedPlant), EditPlantResult.PlantArchived, ArchivePlantResult.PlantArchived),
    PlantReadCase(ReadPlantResult.ReadFailed(plantOffline), EditPlantResult.EditFailed(plantOffline), ArchivePlantResult.ArchiveFailed(plantOffline))
  ).foreach: scenario =>
    test(s"should return ${scenario.edit} and ${scenario.archive} without writing"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val refs      = Refs()
      val manager   = buildPlantManager(refs, plantReadResult = scenario.plantReadResult)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.updatedPlants.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class PlantWriteCase(write: UpdatePlantResult, edit: EditPlantResult, archive: ArchivePlantResult)
  private val updateFailed = PlantWriteCase(
    UpdatePlantResult.UpdateFailed(plantOffline),
    EditPlantResult.EditFailed(plantOffline),
    ArchivePlantResult.ArchiveFailed(plantOffline)
  )
  List(
    PlantWriteCase(UpdatePlantResult.PlantMissing, EditPlantResult.PlantMissing, ArchivePlantResult.PlantMissing),
    PlantWriteCase(UpdatePlantResult.TransitionRejected, EditPlantResult.PlantArchived, ArchivePlantResult.PlantArchived),
    updateFailed
  ).foreach: scenario =>
    test(s"should report ${scenario.write} after attempting edits and archives without refreshing attention"):
      val details = plant.details.copy(location = Location("Kitchen"))
      val edited  = plant.copy(details = details)
      val refs    = Refs()
      val manager = buildPlantManager(refs, updateResult = scenario.write)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.updatedPlants.get(), Vector(edited, archivedPlant))
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should keep an archived plant's history readable but reject starting dormancy"):
    val start   = LocalDate.of(1970, 1, 1)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val refs    = Refs()
    val manager =
      buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(archivedPlant), historyRead = ListDormancyPeriodsResult.Read(Vector(period)))

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector(period)))
    assertEquals(editResult, EditDormancyResult.PlantArchived)
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val registrationDay = LocalDate.of(1970, 1, 1)
  private val openPeriod      = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = registrationDay, maybeEndedAt = None)
  final private case class InvalidTransition(edit: DormancyEdit, periods: Vector[DormancyPeriod], condition: String)
  List(
    InvalidTransition(DormancyEdit.Start, periods = Vector(openPeriod), condition = "a period is already open"),
    InvalidTransition(DormancyEdit.End, periods = Vector.empty, condition = "no period is open")
  ).foreach: scenario =>
    test(s"should reject ${scenario.edit} when ${scenario.condition}"):
      val refs    = Refs()
      val history = ListDormancyPeriodsResult.Read(scenario.periods)
      val manager = buildPlantManager(refs, historyRead = history)

      val result = manager.editDormancy(plant.id, scenario.edit)

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val nextDay        = registrationDay.plusDays(1)
  private val previousPeriod = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = registrationDay, maybeEndedAt = nextDay.some)
  private val currentPeriod  = openPeriod.copy(startedAt = nextDay)
  final private case class InvalidCorrection(reason: String, updates: NonEmptyList[DormancyPeriod])
  List(
    InvalidCorrection(reason = "before registration", updates = NonEmptyList.one(previousPeriod.copy(startedAt = registrationDay.minusDays(1)))),
    InvalidCorrection(reason = "overlapping a previous period", updates = NonEmptyList.one(currentPeriod.copy(startedAt = registrationDay))),
    InvalidCorrection(reason = "in the future", updates = NonEmptyList.one(currentPeriod.copy(startedAt = nextDay.plusDays(1)))),
    InvalidCorrection(reason = "for an unknown ID", updates = NonEmptyList.one(currentPeriod.copy(id = DormancyPeriodId(buildUuid(4).toString)))),
    InvalidCorrection(reason = "with duplicate IDs", updates = NonEmptyList.of(currentPeriod, currentPeriod)),
    InvalidCorrection(reason = "that closes a period", updates = NonEmptyList.one(currentPeriod.copy(maybeEndedAt = nextDay.some)))
  ).foreach: scenario =>
    test(s"should reject a dormancy correction ${scenario.reason} without writing or refreshing attention"):
      val history = ListDormancyPeriodsResult.Read(Vector(previousPeriod, currentPeriod))
      val refs    = Refs()
      val manager = buildPlantManager(refs, now = DormancyDay.toMidnightInstant(nextDay), historyRead = history)

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(scenario.updates))

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class UnreadablePlant(plantReadResult: ReadPlantResult, history: ReadDormancyHistoryResult, edit: EditDormancyResult)
  private val missingPlant = UnreadablePlant(ReadPlantResult.RecordMissing, ReadDormancyHistoryResult.PlantMissing, EditDormancyResult.PlantMissing)
  private val failedPlantRead = UnreadablePlant(
    ReadPlantResult.ReadFailed(plantOffline),
    ReadDormancyHistoryResult.ReadFailed(plantOffline),
    EditDormancyResult.EditFailed(plantOffline)
  )
  List(missingPlant, failedPlantRead).foreach: scenario =>
    test(s"should report ${scenario.history} and ${scenario.edit} without starting dormancy"):
      val refs    = Refs()
      val manager = buildPlantManager(refs, plantReadResult = scenario.plantReadResult)

      val historyResult = manager.readDormancyHistory(plant.id)
      val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

      assertEquals(historyResult, scenario.history)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed period read for both history and dormancy edits"):
    val offline = RuntimeException("dormancy store offline")
    val refs    = Refs()
    val manager = buildPlantManager(refs, historyRead = ListDormancyPeriodsResult.ReadFailed(offline))

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.ReadFailed(offline))
    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed insert when starting dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val nextId  = buildUuid(2)
    val period  = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = LocalDate.of(1970, 1, 1), maybeEndedAt = None)
    val refs    = Refs()
    val manager = buildPlantManager(refs, insertResult = WriteDormancyResult.WriteFailed(offline), nextId = nextId)

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> period))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed period update when ending dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val day     = LocalDate.of(1970, 1, 1)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = day, maybeEndedAt = None)
    val updates = NonEmptyList.one(period.copy(maybeEndedAt = day.some))
    val history = ListDormancyPeriodsResult.Read(Vector(period))
    val refs    = Refs()
    val manager = buildPlantManager(refs, historyRead = history, periodUpdateResult = WriteDormancyResult.WriteFailed(offline))

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class Refs():
    val createdPlants      = AtomicReference(Vector.empty[Plant])
    val updatedPlants      = AtomicReference(Vector.empty[Plant])
    val periodInserts      = AtomicReference(Vector.empty[(PlantId, DormancyPeriod)])
    val periodUpdates      = AtomicReference(Vector.empty[(PlantId, NonEmptyList[DormancyPeriod])])
    val attentionRefreshes = AtomicReference(Vector.empty[Unit])

  private def buildPlantManager(
      refs: Refs = Refs(),
      addResult: AddPlantResult = AddPlantResult.Added,
      plantListResults: Map[PlantStatus, ListPlantsResult] = Map.empty,
      countArchivedResult: => CountArchivedPlantsResult = fail("unexpected archived count"),
      plantReadResult: ReadPlantResult = ReadPlantResult.Found(plant),
      updateResult: UpdatePlantResult = UpdatePlantResult.Updated,
      componentCheck: FindUnavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set.empty),
      now: Instant = Instant.EPOCH,
      historyRead: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty),
      insertResult: WriteDormancyResult = WriteDormancyResult.Written,
      periodUpdateResult: WriteDormancyResult = WriteDormancyResult.Written,
      nextId: UUID = buildUuid(1)
  ) =
    val store = new PlantStore:
      def add(plant: Plant): AddPlantResult =
        refs.createdPlants.updateAndGet(_ :+ plant).pipe(_ => addResult)
      def list(status: PlantStatus): ListPlantsResult =
        plantListResults.getOrElse(status, fail(s"unexpected plant list: $status"))
      def countArchived: CountArchivedPlantsResult = countArchivedResult
      def read(plant: PlantId): ReadPlantResult    = plantReadResult
      def update(plant: Plant): UpdatePlantResult  =
        refs.updatedPlants.updateAndGet(_ :+ plant).pipe(_ => updateResult)
    val substrateCatalog = new SubstrateCatalog:
      def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        componentCheck
      def getSubstrateComponents: GetSubstrateComponentsResult                             = fail("unexpected component list")
      def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult = fail("unexpected component insert")
      def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("unexpected component edit")
      def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult = fail("unexpected component archive")
      def getSubstrateMixes: GetSubstrateMixesResult                                          = fail("unexpected mix list")
      def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("unexpected mix insert")
      def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult = fail("unexpected mix deletion")
    val dormancy = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult                    = historyRead
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
        refs.periodInserts.updateAndGet(_ :+ (plant -> period)).pipe(_ => insertResult)
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
        refs.periodUpdates.updateAndGet(_ :+ (plant -> updates)).pipe(_ => periodUpdateResult)
    val held = ReentrantLock()
    val lock = new ExclusiveLock:
      def exclusively[A](operation: => A): A =
        held.lock()
        try operation
        finally held.unlock()
    val refreshAttention = () =>
      assert(!held.isHeldByCurrentThread, "attention refresh must run outside the plant write lock")
      val _ = refs.attentionRefreshes.updateAndGet(_ :+ ())
    given PlantManagerMetricsApi with
      def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
      def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit = ()
    PlantManager.make(using store, dormancy, substrateCatalog, () => nextId, () => now, lock, refreshAttention)
