package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantStore.{AddPlantResult, ReadPlantResult, UpdatePlantResult}
import gardening.ports.{DormancyStore, PlantManagerMetricsApi, PlantStore}
import gardening.usecases.PlantManager.*
import gardening.usecases.SubstrateComponentReader.FindUnavailableComponentsResult
import io.github.iltotore.iron.{autoRefine, *}
import ox.discard

import java.time.{Instant, LocalDate}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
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
    val store        = ScriptedPlantStore()
    val refresh      = RecordedRefresh()
    val manager      = buildPlantManager(store, refreshAttention = refresh)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(createResult, CreatePlantResult.Created(expected))
    assertEquals(store.added.get(), Vector(expected))
    assertEquals(refresh.runs.get(), 0)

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
    val store     = ScriptedPlantStore()
    val refresh   = RecordedRefresh()
    val manager   = buildPlantManager(store, refreshAttention = refresh)

    val editResult = manager.edit(plant.id, species, maybeNickname = None, location, substrate)

    assertEquals(editResult, EditPlantResult.Edited(expected))
    assertEquals(store.updated.get(), Vector(expected))
    assertEquals(refresh.runs.get(), 0)

  test("should archive an active plant even if its substrate is unavailable and refresh attention after saving"):
    val store   = ScriptedPlantStore()
    val refresh = RecordedRefresh()
    val manager = buildPlantManager(store, components = FindUnavailableComponentsResult.Checked(Set(perlite)), refreshAttention = refresh)

    val archiveResult = manager.archive(plant.id)

    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(store.archived.get(), Vector(plant.id))
    assertEquals(refresh.runs.get(), 1)

  test("should read an empty dormancy history for a plant without periods"):
    val manager = buildPlantManager()

    val historyResult = manager.readDormancyHistory(plant.id)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector.empty))

  private val generatedId = buildUuid(1)

  test("should start dormancy on the day the previous period ended"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val opened   = DormancyPeriod(DormancyPeriodId(generatedId.toString), startedAt = end, maybeEndedAt = None)
    val now      = DormancyDay.toMidnightInstant(end)
    val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(Vector(previous)))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, opened)))
    assertEquals(dormancy.inserted.get(), Vector(plant.id -> opened))
    assertEquals(refresh.runs.get(), 1)

  test("should end dormancy on the day it started"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val current  = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = end, maybeEndedAt = None)
    val closed   = current.copy(maybeEndedAt = end.some)
    val now      = DormancyDay.toMidnightInstant(end)
    val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(Vector(previous, current)))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(dormancy.updated.get(), Vector(plant.id -> NonEmptyList.one(closed)))
    assertEquals(refresh.runs.get(), 1)

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val updates   = NonEmptyList.one(corrected)
    val now       = DormancyDay.toMidnightInstant(start)
    val dormancy  = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(Vector(original)))
    val refresh   = RecordedRefresh()
    val manager   = buildPlantManager(dormancy = dormancy, refreshAttention = refresh, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(updates))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(dormancy.updated.get(), Vector(plant.id -> updates))
    assertEquals(refresh.runs.get(), 1)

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
      val store     = ScriptedPlantStore()
      val manager   = buildPlantManager(store, components = scenario.check)

      val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)
      val editResult   = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(createResult, scenario.registration)
      assertEquals(editResult, scenario.edit)
      assertEquals(store.added.get(), Vector.empty)
      assertEquals(store.updated.get(), Vector.empty)

  test("should report a failed registration write"):
    val failure  = RuntimeException("plant store unavailable")
    val details  = plant.details
    val now      = Instant.EPOCH
    val expected = Plant(PlantId(generatedId.toString), details, now)
    val store    = ScriptedPlantStore(addition = AddPlantResult.AddFailed(failure))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(store, refreshAttention = refresh)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(createResult, CreatePlantResult.CreateFailed(failure))
    assertEquals(store.added.get(), Vector(expected))
    assertEquals(refresh.runs.get(), 0)

  final private case class PlantReadCase(plantReadResult: ReadPlantResult, edit: EditPlantResult)
  private val plantOffline  = RuntimeException("plant store unavailable")
  private val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
  List(
    PlantReadCase(ReadPlantResult.RecordMissing, EditPlantResult.PlantMissing),
    PlantReadCase(ReadPlantResult.Found(archivedPlant), EditPlantResult.PlantArchived),
    PlantReadCase(ReadPlantResult.ReadFailed(plantOffline), EditPlantResult.EditFailed(plantOffline))
  ).foreach: scenario =>
    test(s"should return ${scenario.edit} without writing an edit"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val store     = ScriptedPlantStore(stored = scenario.plantReadResult)
      val refresh   = RecordedRefresh()
      val manager   = buildPlantManager(store, refreshAttention = refresh)

      val editResult = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(editResult, scenario.edit)
      assertEquals(store.updated.get(), Vector.empty)
      assertEquals(refresh.runs.get(), 0)

  List(
    UpdatePlantResult.PlantMissing               -> EditPlantResult.PlantMissing,
    UpdatePlantResult.TransitionRejected         -> EditPlantResult.PlantArchived,
    UpdatePlantResult.UpdateFailed(plantOffline) -> EditPlantResult.EditFailed(plantOffline)
  ).foreach: (revision, expected) =>
    test(s"should return $expected when the store reports $revision for an edit"):
      val details = plant.details.copy(location = Location("Kitchen"))
      val edited  = plant.copy(details = details)
      val store   = ScriptedPlantStore(revision = revision)
      val refresh = RecordedRefresh()
      val manager = buildPlantManager(store, refreshAttention = refresh)

      val editResult = manager.edit(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

      assertEquals(editResult, expected)
      assertEquals(store.updated.get(), Vector(edited))
      assertEquals(refresh.runs.get(), 0)

  List(
    PlantStore.ArchivePlantResult.PlantMissing                -> ArchivePlantResult.PlantMissing,
    PlantStore.ArchivePlantResult.PlantArchived               -> ArchivePlantResult.PlantArchived,
    PlantStore.ArchivePlantResult.ArchiveFailed(plantOffline) -> ArchivePlantResult.ArchiveFailed(plantOffline)
  ).foreach: (archival, expected) =>
    test(s"should return $expected without refreshing attention when the store reports $archival"):
      val store   = ScriptedPlantStore(archival = archival)
      val refresh = RecordedRefresh()
      val manager = buildPlantManager(store, refreshAttention = refresh)

      val archiveResult = manager.archive(plant.id)

      assertEquals(archiveResult, expected)
      assertEquals(store.archived.get(), Vector(plant.id))
      assertEquals(refresh.runs.get(), 0)

  test("should keep an archived plant's history readable but reject starting dormancy"):
    val start    = LocalDate.of(1970, 1, 1)
    val period   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val store    = ScriptedPlantStore(stored = ReadPlantResult.Found(archivedPlant))
    val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(Vector(period)))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(store, dormancy, refreshAttention = refresh)

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector(period)))
    assertEquals(editResult, EditDormancyResult.PlantArchived)
    assertEquals(dormancy.inserted.get(), Vector.empty)
    assertEquals(refresh.runs.get(), 0)

  private val registrationDay = LocalDate.of(1970, 1, 1)
  private val openPeriod      = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = registrationDay, maybeEndedAt = None)
  final private case class InvalidTransition(edit: DormancyEdit, periods: Vector[DormancyPeriod], condition: String)
  List(
    InvalidTransition(DormancyEdit.Start, periods = Vector(openPeriod), condition = "a period is already open"),
    InvalidTransition(DormancyEdit.End, periods = Vector.empty[DormancyPeriod], condition = "no period is open")
  ).foreach: scenario =>
    test(s"should reject ${scenario.edit} when ${scenario.condition}"):
      val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(scenario.periods))
      val refresh  = RecordedRefresh()
      val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh)

      val result = manager.editDormancy(plant.id, scenario.edit)

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(dormancy.inserted.get(), Vector.empty)
      assertEquals(dormancy.updated.get(), Vector.empty)
      assertEquals(refresh.runs.get(), 0)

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
      val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.Read(Vector(previousPeriod, currentPeriod)))
      val refresh  = RecordedRefresh()
      val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh, now = DormancyDay.toMidnightInstant(nextDay))

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(scenario.updates))

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(dormancy.updated.get(), Vector.empty)
      assertEquals(refresh.runs.get(), 0)

  final private case class UnreadablePlant(plantReadResult: ReadPlantResult, history: ReadDormancyHistoryResult, edit: EditDormancyResult)
  private val missingPlant = UnreadablePlant(ReadPlantResult.RecordMissing, ReadDormancyHistoryResult.PlantMissing, EditDormancyResult.PlantMissing)
  private val failedPlantRead = UnreadablePlant(
    ReadPlantResult.ReadFailed(plantOffline),
    ReadDormancyHistoryResult.ReadFailed(plantOffline),
    EditDormancyResult.EditFailed(plantOffline)
  )
  List(missingPlant, failedPlantRead).foreach: scenario =>
    test(s"should report ${scenario.history} and ${scenario.edit} without starting dormancy"):
      val store    = ScriptedPlantStore(stored = scenario.plantReadResult)
      val dormancy = ScriptedDormancyStore()
      val refresh  = RecordedRefresh()
      val manager  = buildPlantManager(store, dormancy, refreshAttention = refresh)

      val historyResult = manager.readDormancyHistory(plant.id)
      val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

      assertEquals(historyResult, scenario.history)
      assertEquals(editResult, scenario.edit)
      assertEquals(dormancy.inserted.get(), Vector.empty)
      assertEquals(refresh.runs.get(), 0)

  test("should report a failed period read for both history and dormancy edits"):
    val offline  = RuntimeException("dormancy store offline")
    val dormancy = ScriptedDormancyStore(history = ListDormancyPeriodsResult.ReadFailed(offline))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh)

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.ReadFailed(offline))
    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(dormancy.inserted.get(), Vector.empty)
    assertEquals(refresh.runs.get(), 0)

  test("should report a failed insert when starting dormancy without refreshing attention"):
    val offline  = RuntimeException("dormancy store offline")
    val period   = DormancyPeriod(DormancyPeriodId(generatedId.toString), startedAt = LocalDate.of(1970, 1, 1), maybeEndedAt = None)
    val dormancy = ScriptedDormancyStore(insertion = WriteDormancyResult.WriteFailed(offline))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh)

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(dormancy.inserted.get(), Vector(plant.id -> period))
    assertEquals(refresh.runs.get(), 0)

  test("should report a failed period update when ending dormancy without refreshing attention"):
    val offline  = RuntimeException("dormancy store offline")
    val day      = LocalDate.of(1970, 1, 1)
    val period   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = day, maybeEndedAt = None)
    val updates  = NonEmptyList.one(period.copy(maybeEndedAt = day.some))
    val history  = ListDormancyPeriodsResult.Read(Vector(period))
    val dormancy = ScriptedDormancyStore(history = history, revision = WriteDormancyResult.WriteFailed(offline))
    val refresh  = RecordedRefresh()
    val manager  = buildPlantManager(dormancy = dormancy, refreshAttention = refresh)

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(dormancy.updated.get(), Vector(plant.id -> updates))
    assertEquals(refresh.runs.get(), 0)

  final private class ScriptedPlantStore(
      stored: ReadPlantResult = ReadPlantResult.Found(plant),
      addition: AddPlantResult = AddPlantResult.Added,
      revision: UpdatePlantResult = UpdatePlantResult.Updated,
      archival: PlantStore.ArchivePlantResult = PlantStore.ArchivePlantResult.Archived
  ) extends PlantStore:
    val added    = AtomicReference(Vector.empty[Plant])
    val updated  = AtomicReference(Vector.empty[Plant])
    val archived = AtomicReference(Vector.empty[PlantId])

    def add(plant: Plant): AddPlantResult                      = added.updateAndGet(_ :+ plant).pipe(_ => addition)
    def read(plant: PlantId): ReadPlantResult                  = stored
    def update(plant: Plant): UpdatePlantResult                = updated.updateAndGet(_ :+ plant).pipe(_ => revision)
    def archive(plant: PlantId): PlantStore.ArchivePlantResult = archived.updateAndGet(_ :+ plant).pipe(_ => archival)

  final private class ScriptedDormancyStore(
      history: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty),
      insertion: WriteDormancyResult = WriteDormancyResult.Written,
      revision: WriteDormancyResult = WriteDormancyResult.Written
  ) extends DormancyStore:
    val inserted = AtomicReference(Vector.empty[(PlantId, DormancyPeriod)])
    val updated  = AtomicReference(Vector.empty[(PlantId, NonEmptyList[DormancyPeriod])])

    def listPeriods(plant: PlantId): ListDormancyPeriodsResult                    = history
    def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
      inserted.updateAndGet(_ :+ (plant -> period)).pipe(_ => insertion)
    def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
      updated.updateAndGet(_ :+ (plant -> updates)).pipe(_ => revision)

  final private class RecordedRefresh extends (() => Unit):
    val runs = AtomicInteger(0)

    def apply(): Unit = runs.incrementAndGet().discard

  private def buildPlantManager(
      store: PlantStore = ScriptedPlantStore(),
      dormancy: DormancyStore = ScriptedDormancyStore(),
      components: FindUnavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set.empty),
      refreshAttention: () => Unit = RecordedRefresh(),
      now: Instant = Instant.EPOCH
  ) =
    val reader: SubstrateComponentReader = _ => components
    given PlantManagerMetricsApi         = _ => ()
    PlantManager.make(using store, dormancy, reader, () => generatedId, () => now, refreshAttention)
