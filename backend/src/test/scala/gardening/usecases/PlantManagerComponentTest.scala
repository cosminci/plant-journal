package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.capabilities.{ExclusiveLock, TestImplicits}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.{DormancyStore, PlantManagerMetricsApi, PlantStore}
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantStore.{AddPlantResult, CountArchivedPlantsResult, ListPlantsResult, ReadPlantResult, UpdatePlantResult}
import gardening.ports.SubstrateStore.{AddSubstrateComponentResult, DeleteSubstrateMixResult, GetSubstrateComponentsResult, GetSubstrateMixesResult}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditDormancyResult, EditPlantResult, ReadDormancyHistoryResult}
import gardening.usecases.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult, FindUnavailableComponentsResult}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.autoRefine

import java.time.{Instant, LocalDate}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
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
    val available    = FindUnavailableComponentsResult.Checked(Set.empty)
    val refs         = Refs()
    val manager      = buildPlantManager(refs, addResult = AddPlantResult.Added, componentCheck = available, now = registeredAt, nextId = id)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(createResult, CreatePlantResult.Created(expected))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.checkedComponents.get(), Vector(Set(perlite)))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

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
    val available = FindUnavailableComponentsResult.Checked(Set.empty)
    val refs      = Refs()
    val manager   =
      buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), updateResult = UpdatePlantResult.Updated, componentCheck = available)

    val editResult = manager.edit(plant.id, species, maybeNickname = None, location, substrate)

    assertEquals(editResult, EditPlantResult.Edited(expected))
    assertEquals(refs.updatedPlants.get(), Vector(expected))
    assertEquals(refs.checkedComponents.get(), Vector(Set(leca)))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  test("should archive an active plant without checking its substrate and refresh attention after saving"):
    val archived = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), updateResult = UpdatePlantResult.Updated)

    val archiveResult = manager.archive(plant.id)

    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(refs.updatedPlants.get(), Vector(archived))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector(Vector(archived)))

  test("should list active and archived plants and publish their display names"):
    val unnamed          = plant.copy(id = PlantId(buildUuid(2).toString), details = plant.details.copy(maybeNickname = None))
    val archived         = unnamed.copy(id = PlantId(buildUuid(9).toString), details = unnamed.details.copy(status = PlantStatus.Archived))
    val activePlants     = Vector(plant, unnamed)
    val archivedPlants   = Vector(archived)
    val plantListResults = Map(
      PlantStatus.Active   -> ListPlantsResult.Listed(activePlants),
      PlantStatus.Archived -> ListPlantsResult.Listed(archivedPlants)
    )
    val expectedNames = Vector(
      PlantStatus.Active   -> Vector(plant.id -> "Fern", unnamed.id -> "Ficus lyrata"),
      PlantStatus.Archived -> Vector(archived.id -> "Ficus lyrata")
    )
    val refs    = Refs()
    val manager = buildPlantManager(refs, plantListResults = plantListResults)

    val activePlantsResult   = manager.list(PlantStatus.Active)
    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(activePlantsResult, ListPlantsResult.Listed(activePlants))
    assertEquals(archivedPlantsResult, ListPlantsResult.Listed(archivedPlants))
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active, PlantStatus.Archived))
    assertEquals(refs.displayNameWrites.get(), expectedNames)

  test("should report a failed archived plant read without publishing archived display names"):
    val failure          = RuntimeException("archived read failed")
    val plantListResults = Map(
      PlantStatus.Active   -> ListPlantsResult.Listed(Vector(plant)),
      PlantStatus.Archived -> ListPlantsResult.ReadFailed(failure)
    )
    val refs    = Refs()
    val manager = buildPlantManager(refs, plantListResults = plantListResults)

    val _                    = manager.list(PlantStatus.Active)
    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(archivedPlantsResult, ListPlantsResult.ReadFailed(failure))
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active, PlantStatus.Archived))
    assertEquals(refs.displayNameWrites.get(), Vector(PlantStatus.Active -> Vector(plant.id -> "Fern")))

  private val countFailure = RuntimeException("count unavailable")
  List(CountArchivedPlantsResult.Counted(4L), CountArchivedPlantsResult.ReadFailed(countFailure)).foreach: expected =>
    test(s"should return $expected from the archived count independently of plant lists"):
      val refs    = Refs()
      val manager = buildPlantManager(refs, countArchivedResult = expected)

      val countArchivedResult = manager.countArchived

      assertEquals(countArchivedResult, expected)

  test("should read an empty dormancy history for a plant without periods"):
    val refs    = Refs()
    val manager = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), historyRead = ListDormancyPeriodsResult.Read(Vector.empty))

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
    val manager  = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      now = now,
      historyRead = history,
      insertResult = WriteDormancyResult.Written,
      nextId = nextId
    )

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector(Vector.empty))

  test("should end dormancy on the day it started"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val current  = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = end, maybeEndedAt = None)
    val closed   = current.copy(maybeEndedAt = end.some)
    val now      = DormancyDay.toMidnightInstant(end)
    val history  = ListDormancyPeriodsResult.Read(Vector(previous, current))
    val refs     = Refs()
    val manager  = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      now = now,
      historyRead = history,
      periodUpdateResult = WriteDormancyResult.Written
    )

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector(Vector.empty))

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val updates   = NonEmptyList.one(corrected)
    val now       = DormancyDay.toMidnightInstant(start)
    val history   = ListDormancyPeriodsResult.Read(Vector(original))
    val refs      = Refs()
    val manager   = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      now = now,
      historyRead = history,
      periodUpdateResult = WriteDormancyResult.Written
    )

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(updates))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector(Vector.empty))

  test("should refresh attention after releasing the plant lock for dormancy edits and archives"):
    val nextId                 = buildUuid(2)
    val period                 = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = LocalDate.of(1970, 1, 1), maybeEndedAt = None)
    val archived               = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs                   = Refs()
    val refreshCountsAtRelease = AtomicReference(Vector.empty[Int])
    val lock                   = new ExclusiveLock:
      def exclusively[A](operation: => A): A =
        try operation
        finally
          val _ = refreshCountsAtRelease.updateAndGet(_ :+ refs.plantUpdatesAtRefresh.get().size)
    val manager = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      updateResult = UpdatePlantResult.Updated,
      now = Instant.EPOCH,
      historyRead = ListDormancyPeriodsResult.Read(Vector.empty),
      insertResult = WriteDormancyResult.Written,
      nextId = nextId,
      lock = lock
    )

    val dormancyResult = manager.editDormancy(plant.id, DormancyEdit.Start)
    val archiveResult  = manager.archive(plant.id)

    assertEquals(dormancyResult, EditDormancyResult.Edited(Vector(period)))
    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(refreshCountsAtRelease.get(), Vector(0, 1))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector(Vector.empty, Vector(archived)))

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
      val manager   = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), componentCheck = scenario.check)

      val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)
      val editResult   = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(createResult, scenario.registration)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.checkedComponents.get(), Vector(Set(leca), Set(leca)))

  test("should report a failed registration write"):
    val failure   = RuntimeException("plant store unavailable")
    val details   = plant.details
    val now       = Instant.EPOCH
    val nextId    = buildUuid(2)
    val expected  = Plant(PlantId(nextId.toString), details, now)
    val available = FindUnavailableComponentsResult.Checked(Set.empty)
    val refs      = Refs()
    val manager   = buildPlantManager(refs, addResult = AddPlantResult.AddFailed(failure), componentCheck = available, now = now, nextId = nextId)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(createResult, CreatePlantResult.CreateFailed(failure))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  final private case class PlantReadCase(plantReadResult: ReadPlantResult, edit: EditPlantResult, archive: ArchivePlantResult)
  private val plantOffline  = RuntimeException("plant store unavailable")
  private val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
  List(
    PlantReadCase(ReadPlantResult.RecordMissing, EditPlantResult.PlantMissing, ArchivePlantResult.PlantMissing),
    PlantReadCase(ReadPlantResult.Found(archivedPlant), EditPlantResult.PlantArchived, ArchivePlantResult.PlantArchived),
    PlantReadCase(ReadPlantResult.ReadFailed(plantOffline), EditPlantResult.EditFailed(plantOffline), ArchivePlantResult.ArchiveFailed(plantOffline))
  ).foreach: scenario =>
    test(s"should return ${scenario.edit} and ${scenario.archive} without checking substrate or writing"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val refs      = Refs()
      val manager   = buildPlantManager(refs, plantReadResult = scenario.plantReadResult)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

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
      val details   = plant.details.copy(location = Location("Kitchen"))
      val edited    = plant.copy(details = details)
      val available = FindUnavailableComponentsResult.Checked(Set.empty)
      val refs      = Refs()
      val manager = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), updateResult = scenario.write, componentCheck = available)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.updatedPlants.get(), Vector(edited, archivedPlant))
      assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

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
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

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
      val manager = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), now = Instant.EPOCH, historyRead = history)

      val result = manager.editDormancy(plant.id, scenario.edit)

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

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
      val manager =
        buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), now = DormancyDay.toMidnightInstant(nextDay), historyRead = history)

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(scenario.updates))

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  final private case class UnreadablePlant(plantReadResult: ReadPlantResult, history: ReadDormancyHistoryResult, edit: EditDormancyResult)
  private val missingPlant = UnreadablePlant(ReadPlantResult.RecordMissing, ReadDormancyHistoryResult.PlantMissing, EditDormancyResult.PlantMissing)
  private val failedPlantRead = UnreadablePlant(
    ReadPlantResult.ReadFailed(plantOffline),
    ReadDormancyHistoryResult.ReadFailed(plantOffline),
    EditDormancyResult.EditFailed(plantOffline)
  )
  List(missingPlant, failedPlantRead).foreach: scenario =>
    test(s"should not read periods or edit dormancy when the plant read returns ${scenario.plantReadResult}"):
      val refs    = Refs()
      val manager = buildPlantManager(refs, plantReadResult = scenario.plantReadResult)

      val historyResult = manager.readDormancyHistory(plant.id)
      val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

      assertEquals(historyResult, scenario.history)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  test("should report a failed period read for both history and dormancy edits"):
    val offline = RuntimeException("dormancy store offline")
    val refs    = Refs()
    val manager = buildPlantManager(refs, plantReadResult = ReadPlantResult.Found(plant), historyRead = ListDormancyPeriodsResult.ReadFailed(offline))

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.ReadFailed(offline))
    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  test("should report a failed insert when starting dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val nextId  = buildUuid(2)
    val period  = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = LocalDate.of(1970, 1, 1), maybeEndedAt = None)
    val history = ListDormancyPeriodsResult.Read(Vector.empty)
    val refs    = Refs()
    val manager = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      now = Instant.EPOCH,
      historyRead = history,
      insertResult = WriteDormancyResult.WriteFailed(offline),
      nextId = nextId
    )

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> period))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  test("should report a failed period update when ending dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val day     = LocalDate.of(1970, 1, 1)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = day, maybeEndedAt = None)
    val updates = NonEmptyList.one(period.copy(maybeEndedAt = day.some))
    val history = ListDormancyPeriodsResult.Read(Vector(period))
    val refs    = Refs()
    val manager = buildPlantManager(
      refs,
      plantReadResult = ReadPlantResult.Found(plant),
      now = Instant.EPOCH,
      historyRead = history,
      periodUpdateResult = WriteDormancyResult.WriteFailed(offline)
    )

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.plantUpdatesAtRefresh.get(), Vector.empty)

  final private case class Refs():
    val createdPlants         = AtomicReference(Vector.empty[Plant])
    val updatedPlants         = AtomicReference(Vector.empty[Plant])
    val requestedStatuses     = AtomicReference(Vector.empty[PlantStatus])
    val checkedComponents     = AtomicReference(Vector.empty[Set[SubstrateComponentId]])
    val periodInserts         = AtomicReference(Vector.empty[(PlantId, DormancyPeriod)])
    val periodUpdates         = AtomicReference(Vector.empty[(PlantId, NonEmptyList[DormancyPeriod])])
    val plantUpdatesAtRefresh = AtomicReference(Vector.empty[Vector[Plant]])
    val displayNameWrites     = AtomicReference(Vector.empty[(PlantStatus, Vector[(PlantId, String)])])

  private def buildPlantManager(
      refs: Refs,
      addResult: => AddPlantResult = fail("unexpected plant insert"),
      plantListResults: Map[PlantStatus, ListPlantsResult] = Map.empty,
      countArchivedResult: => CountArchivedPlantsResult = fail("unexpected archived count"),
      plantReadResult: => ReadPlantResult = fail("unexpected plant read"),
      updateResult: => UpdatePlantResult = fail("unexpected plant update"),
      componentCheck: => FindUnavailableComponentsResult = fail("unexpected substrate validation"),
      now: => Instant = fail("unexpected clock read"),
      historyRead: => ListDormancyPeriodsResult = fail("unexpected dormancy history read"),
      insertResult: => WriteDormancyResult = fail("unexpected period insert"),
      periodUpdateResult: => WriteDormancyResult = fail("unexpected period update"),
      nextId: => UUID = fail("unexpected ID generation"),
      lock: ExclusiveLock = ExclusiveLock.make()
  ) =
    val store = new PlantStore:
      def add(plant: Plant): AddPlantResult =
        refs.createdPlants.updateAndGet(_ :+ plant).pipe(_ => addResult)
      def list(status: PlantStatus): ListPlantsResult =
        refs.requestedStatuses.updateAndGet(_ :+ status)
        plantListResults.getOrElse(status, fail(s"unexpected plant list: $status"))
      def countArchived: CountArchivedPlantsResult = countArchivedResult
      def read(plant: PlantId): ReadPlantResult    = plantReadResult
      def update(plant: Plant): UpdatePlantResult  =
        refs.updatedPlants.updateAndGet(_ :+ plant).pipe(_ => updateResult)
    val substrateCatalog = new SubstrateCatalog:
      def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        refs.checkedComponents.updateAndGet(_ :+ selected).pipe(_ => componentCheck)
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
    val refreshAttention = () =>
      val _ = refs.plantUpdatesAtRefresh.updateAndGet(_ :+ refs.updatedPlants.get())
    val metrics = new PlantManagerMetricsApi:
      def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
      def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit =
        refs.displayNameWrites.updateAndGet(_ :+ (status -> plants)): Unit
    PlantManager.make(using store, dormancy, substrateCatalog, () => nextId, () => now, lock, refreshAttention)(using log, metrics)
