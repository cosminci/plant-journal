package gardening.usecases.plants

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.domain.attention.AttentionProjection
import gardening.domain.plants.*
import gardening.usecases.DormancyStore
import gardening.usecases.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.usecases.attention.PlantAttentionMonitor
import gardening.usecases.plants.PlantManager.*
import gardening.usecases.plants.PlantStore.{AddPlantResult, ReadPlantResult, UpdatePlantResult}
import gardening.usecases.plants.{PlantManagerMetricsApi, PlantStore}
import gardening.usecases.substrates.SubstrateComponentReader
import gardening.usecases.substrates.SubstrateComponentReader.FindUnavailableComponentsResult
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
    val plants       = PlantReplies(add = AddPlantResult.Added)
    val available    = Map(Set(perlite) -> FindUnavailableComponentsResult.Checked(Set.empty))
    val refs         = Refs()
    val manager      = buildPlantManager(refs, plants, available, now = registeredAt)(using () => id)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(createResult, CreatePlantResult.Created(expected))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), 0)

  private val generatedId = buildUuid(1)

  private given IdGenerator = () => generatedId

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
    val plants    = PlantReplies(read = ReadPlantResult.Found(plant), update = UpdatePlantResult.Updated)
    val refs      = Refs()
    val manager   = buildPlantManager(refs, plants, Map(Set(leca) -> FindUnavailableComponentsResult.Checked(Set.empty)))

    val editResult = manager.edit(plant.id, species, maybeNickname = None, location, substrate)

    assertEquals(editResult, EditPlantResult.Edited(expected))
    assertEquals(refs.updatedPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), 0)

  test("should archive an active plant even if its substrate is unavailable and refresh attention after saving"):
    val plants  = PlantReplies(archive = PlantStore.ArchivePlantResult.Archived)
    val refs    = Refs()
    val manager = buildPlantManager(refs, plants)

    val archiveResult = manager.archive(plant.id)

    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(refs.archivedPlants.get(), Vector(plant.id))
    assertEquals(refs.attentionRefreshes.get(), 1)

  private val activePlant = PlantReplies(read = ReadPlantResult.Found(plant))

  test("should read an empty dormancy history for a plant without periods"):
    val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector.empty))
    val manager  = buildPlantManager(plants = activePlant, dormancy = dormancy)

    val historyResult = manager.readDormancyHistory(plant.id)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector.empty))

  test("should start dormancy on the day the previous period ended"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val opened   = DormancyPeriod(DormancyPeriodId(generatedId.toString), startedAt = end, maybeEndedAt = None)
    val now      = DormancyDay.toMidnightInstant(end)
    val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector(previous)), insertPeriod = WriteDormancyResult.Written)
    val refs     = Refs()
    val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.attentionRefreshes.get(), 1)

  test("should end dormancy on the day it started"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val current  = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = end, maybeEndedAt = None)
    val closed   = current.copy(maybeEndedAt = end.some)
    val now      = DormancyDay.toMidnightInstant(end)
    val dormancy =
      DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector(previous, current)), updatePeriods = WriteDormancyResult.Written)
    val refs    = Refs()
    val manager = buildPlantManager(refs, activePlant, dormancy = dormancy, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))
    assertEquals(refs.attentionRefreshes.get(), 1)

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val updates   = NonEmptyList.one(corrected)
    val now       = DormancyDay.toMidnightInstant(start)
    val dormancy  = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector(original)), updatePeriods = WriteDormancyResult.Written)
    val refs      = Refs()
    val manager   = buildPlantManager(refs, activePlant, dormancy = dormancy, now = now)

    val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(updates))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), 1)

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
      val manager   = buildPlantManager(refs, activePlant, Map(Set(leca) -> scenario.check))

      val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)
      val editResult   = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(createResult, scenario.registration)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.createdPlants.get(), Vector.empty)
      assertEquals(refs.updatedPlants.get(), Vector.empty)

  private val perliteAvailable = Map(Set(perlite) -> FindUnavailableComponentsResult.Checked(Set.empty))

  test("should report a failed registration write"):
    val failure  = RuntimeException("plant store unavailable")
    val details  = plant.details
    val now      = Instant.EPOCH
    val expected = Plant(PlantId(generatedId.toString), details, now)
    val plants   = PlantReplies(add = AddPlantResult.AddFailed(failure))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, plants, perliteAvailable, now = now)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(createResult, CreatePlantResult.CreateFailed(failure))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), 0)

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
      val plants    = PlantReplies(read = scenario.plantReadResult)
      val refs      = Refs()
      val manager   = buildPlantManager(refs, plants)

      val editResult = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(editResult, scenario.edit)
      assertEquals(refs.updatedPlants.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), 0)

  List(
    UpdatePlantResult.PlantMissing               -> EditPlantResult.PlantMissing,
    UpdatePlantResult.TransitionRejected         -> EditPlantResult.PlantArchived,
    UpdatePlantResult.UpdateFailed(plantOffline) -> EditPlantResult.EditFailed(plantOffline)
  ).foreach: (revision, expected) =>
    test(s"should return $expected when the store reports $revision for an edit"):
      val details = plant.details.copy(location = Location("Kitchen"))
      val edited  = plant.copy(details = details)
      val plants  = PlantReplies(read = ReadPlantResult.Found(plant), update = revision)
      val refs    = Refs()
      val manager = buildPlantManager(refs, plants, perliteAvailable)

      val editResult = manager.edit(plant.id, details.species, details.maybeNickname, details.location, details.substrate)

      assertEquals(editResult, expected)
      assertEquals(refs.updatedPlants.get(), Vector(edited))
      assertEquals(refs.attentionRefreshes.get(), 0)

  List(
    PlantStore.ArchivePlantResult.PlantMissing                -> ArchivePlantResult.PlantMissing,
    PlantStore.ArchivePlantResult.PlantArchived               -> ArchivePlantResult.PlantArchived,
    PlantStore.ArchivePlantResult.ArchiveFailed(plantOffline) -> ArchivePlantResult.ArchiveFailed(plantOffline)
  ).foreach: (archival, expected) =>
    test(s"should return $expected without refreshing attention when the store reports $archival"):
      val plants  = PlantReplies(archive = archival)
      val refs    = Refs()
      val manager = buildPlantManager(refs, plants)

      val archiveResult = manager.archive(plant.id)

      assertEquals(archiveResult, expected)
      assertEquals(refs.archivedPlants.get(), Vector(plant.id))
      assertEquals(refs.attentionRefreshes.get(), 0)

  test("should keep an archived plant's history readable but reject starting dormancy"):
    val start    = LocalDate.of(1970, 1, 1)
    val period   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val plants   = PlantReplies(read = ReadPlantResult.Found(archivedPlant))
    val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector(period)))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, plants, dormancy = dormancy)

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector(period)))
    assertEquals(editResult, EditDormancyResult.PlantArchived)
    assertEquals(refs.periodInserts.get(), Vector.empty)
    assertEquals(refs.attentionRefreshes.get(), 0)

  private val registrationDay = LocalDate.of(1970, 1, 1)
  private val openPeriod      = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = registrationDay, maybeEndedAt = None)
  final private case class InvalidTransition(edit: DormancyEdit, periods: Vector[DormancyPeriod], condition: String)
  List(
    InvalidTransition(DormancyEdit.Start, periods = Vector(openPeriod), condition = "a period is already open"),
    InvalidTransition(DormancyEdit.End, periods = Vector.empty[DormancyPeriod], condition = "no period is open")
  ).foreach: scenario =>
    test(s"should reject ${scenario.edit} when ${scenario.condition}"):
      val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(scenario.periods))
      val refs     = Refs()
      val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy)

      val result = manager.editDormancy(plant.id, scenario.edit)

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), 0)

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
      val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.Read(Vector(previousPeriod, currentPeriod)))
      val refs     = Refs()
      val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy, now = DormancyDay.toMidnightInstant(nextDay))

      val result = manager.editDormancy(plant.id, DormancyEdit.CorrectDates(scenario.updates))

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), 0)

  final private case class UnreadablePlant(plantReadResult: ReadPlantResult, history: ReadDormancyHistoryResult, edit: EditDormancyResult)
  private val missingPlant = UnreadablePlant(ReadPlantResult.RecordMissing, ReadDormancyHistoryResult.PlantMissing, EditDormancyResult.PlantMissing)
  private val failedPlantRead = UnreadablePlant(
    ReadPlantResult.ReadFailed(plantOffline),
    ReadDormancyHistoryResult.ReadFailed(plantOffline),
    EditDormancyResult.EditFailed(plantOffline)
  )
  List(missingPlant, failedPlantRead).foreach: scenario =>
    test(s"should report ${scenario.history} and ${scenario.edit} without starting dormancy"):
      val plants  = PlantReplies(read = scenario.plantReadResult)
      val refs    = Refs()
      val manager = buildPlantManager(refs, plants)

      val historyResult = manager.readDormancyHistory(plant.id)
      val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

      assertEquals(historyResult, scenario.history)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), 0)

  test("should report a failed period read for both history and dormancy edits"):
    val offline  = RuntimeException("dormancy store offline")
    val dormancy = DormancyReplies(listPeriods = ListDormancyPeriodsResult.ReadFailed(offline))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy)

    val historyResult = manager.readDormancyHistory(plant.id)
    val editResult    = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.ReadFailed(offline))
    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodInserts.get(), Vector.empty)
    assertEquals(refs.attentionRefreshes.get(), 0)

  test("should report a failed insert when starting dormancy without refreshing attention"):
    val offline  = RuntimeException("dormancy store offline")
    val day      = LocalDate.of(1970, 1, 1)
    val period   = DormancyPeriod(DormancyPeriodId(generatedId.toString), startedAt = day, maybeEndedAt = None)
    val history  = ListDormancyPeriodsResult.Read(Vector.empty)
    val dormancy = DormancyReplies(listPeriods = history, insertPeriod = WriteDormancyResult.WriteFailed(offline))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy, now = DormancyDay.toMidnightInstant(day))

    val result = manager.editDormancy(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> period))
    assertEquals(refs.attentionRefreshes.get(), 0)

  test("should report a failed period update when ending dormancy without refreshing attention"):
    val offline  = RuntimeException("dormancy store offline")
    val day      = LocalDate.of(1970, 1, 1)
    val period   = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = day, maybeEndedAt = None)
    val updates  = NonEmptyList.one(period.copy(maybeEndedAt = day.some))
    val history  = ListDormancyPeriodsResult.Read(Vector(period))
    val dormancy = DormancyReplies(listPeriods = history, updatePeriods = WriteDormancyResult.WriteFailed(offline))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, activePlant, dormancy = dormancy, now = DormancyDay.toMidnightInstant(day))

    val result = manager.editDormancy(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), 0)

  final private case class Refs():
    val createdPlants      = AtomicReference(Vector.empty[Plant])
    val updatedPlants      = AtomicReference(Vector.empty[Plant])
    val archivedPlants     = AtomicReference(Vector.empty[PlantId])
    val periodInserts      = AtomicReference(Vector.empty[(PlantId, DormancyPeriod)])
    val periodUpdates      = AtomicReference(Vector.empty[(PlantId, NonEmptyList[DormancyPeriod])])
    val attentionRefreshes = AtomicInteger(0)

  final private case class PlantReplies(
      read: ReadPlantResult = ReadPlantResult.Found(plant),
      add: AddPlantResult = AddPlantResult.Added,
      update: UpdatePlantResult = UpdatePlantResult.Updated,
      archive: PlantStore.ArchivePlantResult = PlantStore.ArchivePlantResult.Archived
  )

  final private case class DormancyReplies(
      listPeriods: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty),
      insertPeriod: WriteDormancyResult = WriteDormancyResult.Written,
      updatePeriods: WriteDormancyResult = WriteDormancyResult.Written
  )

  private def buildPlantManager(
      refs: Refs = Refs(),
      plants: PlantReplies,
      componentChecks: Map[Set[SubstrateComponentId], FindUnavailableComponentsResult] = Map.empty,
      dormancy: DormancyReplies = DormancyReplies(),
      now: Instant = Instant.EPOCH
  )(using ids: IdGenerator) =
    val plantStore = new PlantStore:
      def add(plant: Plant): AddPlantResult                      = refs.createdPlants.updateAndGet(_ :+ plant).pipe(_ => plants.add)
      def read(plant: PlantId): ReadPlantResult                  = plants.read
      def update(plant: Plant): UpdatePlantResult                = refs.updatedPlants.updateAndGet(_ :+ plant).pipe(_ => plants.update)
      def archive(plant: PlantId): PlantStore.ArchivePlantResult = refs.archivedPlants.updateAndGet(_ :+ plant).pipe(_ => plants.archive)
    val dormancyStore = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult                    = dormancy.listPeriods
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
        refs.periodInserts.updateAndGet(_ :+ (plant -> period)).pipe(_ => dormancy.insertPeriod)
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
        refs.periodUpdates.updateAndGet(_ :+ (plant -> updates)).pipe(_ => dormancy.updatePeriods)
    val components: SubstrateComponentReader = requested => componentChecks.getOrElse(requested, fail(s"unexpected component check of $requested"))
    val attention                            = new PlantAttentionMonitor:
      def current: AttentionProjection                               = AttentionProjection(Instant.EPOCH, Vector.empty)
      def refreshAll(): PlantAttentionMonitor.RefreshAttentionResult =
        refs.attentionRefreshes.incrementAndGet().discard
        PlantAttentionMonitor.RefreshAttentionResult.Refreshed(current)
    given PlantManagerMetricsApi = _ => ()
    PlantManager.make(using plantStore, dormancyStore, attention, components, ids, () => now)
