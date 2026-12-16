package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.ExclusiveLock
import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.operations.ActionType.NoAction
import gardening.domain.operations.ActionType.Pesticide
import gardening.domain.operations.ActionType.Watered
import gardening.domain.operations.MoistureLevel.Wet
import gardening.domain.operations.OperationDetails.Care
import gardening.domain.operations.OperationDetails.Repot
import gardening.domain.plants.*
import gardening.ports.OperationLedgerMetricsApi
import gardening.ports.OperationStore
import gardening.ports.OperationStore.AddOperationResult
import gardening.ports.OperationStore.EditOperationResult
import gardening.ports.OperationStore.GetLatestRepotResult
import gardening.ports.OperationStore.GetOperationDateRangeResult
import gardening.ports.OperationStore.GetOperationResult
import gardening.ports.OperationStore.GetOperationsResult
import gardening.ports.OperationStore.InvalidOperationReferences
import gardening.ports.OperationStore.RemoveOperationResult
import gardening.ports.PesticideStore.AddPesticideResult
import gardening.ports.PesticideStore.ListPesticidesResult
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
import gardening.usecases.OperationLedger.DeleteOperationResult
import gardening.usecases.OperationLedger.LogOperationResult
import gardening.usecases.PesticideCatalog.ChangePesticideResult
import gardening.usecases.PesticideCatalog.FindUnavailablePesticidesResult
import gardening.usecases.SubstrateCatalog.AddSubstrateMixResult
import gardening.usecases.SubstrateCatalog.ChangeSubstrateComponentResult
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult
import io.github.iltotore.iron.autoRefine

import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class OperationLedgerComponentTest extends munit.FunSuite with TestImplicits:

  private val plantId     = PlantId("ficus")
  private val date        = Instant.parse("2026-01-01T10:00:00Z")
  private val perliteId   = SubstrateComponentId(buildUuid(3))
  private val substrate   = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid substrate"))
  private val care        = Care(actions = Set(Watered), pesticides = Set.empty, moisture = Wet, maybeNote = Note("Leaves curling").some)
  private val repot       = Repot(substrate, maybeNote = none)
  private val activePlant =
    Plant(
      plantId,
      PlantDetails(Species("Ficus"), maybeNickname = none, Location("Office"), substrate, PlantStatus.Active),
      registeredAt = Instant.EPOCH
    )

  test("should log care at the caller's instant without changing the plant's substrate"):
    val recordedAt = date.plusSeconds(120)
    val id         = OperationId(buildUuid(1).toString)
    val refs       = Refs()
    val ledger     = buildOperationLedger(refs)

    val result = ledger.logOperation(plantId, recordedAt, care)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, recordedAt, care), maybePlantSubstrate = None)))

  test("should update substrate when logging the plant's first repot"):
    val refs   = Refs()
    val ledger = buildOperationLedger(refs)

    val result = ledger.logOperation(plantId, date, repot)

    val id = OperationId(buildUuid(1).toString)
    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, date, repot), maybePlantSubstrate = substrate.some)))

  test("should order logged repots by date then id before updating substrate"):
    val previous = Operation(OperationId(buildUuid(1).toString), plantId, date, repot)
    val cases    = List(
      (id = buildUuid(2), date = date.minusNanos(1), expectedSubstrate = None),
      (id = buildUuid(0), date = date, expectedSubstrate = None),
      (id = buildUuid(1), date = date, expectedSubstrate = substrate.some),
      (id = buildUuid(2), date = date, expectedSubstrate = substrate.some),
      (id = buildUuid(0), date = date.plusNanos(1), expectedSubstrate = substrate.some)
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val id     = OperationId(scenario.id.toString)
      val ledger = buildOperationLedger(
        refs,
        getLatestRepotResult = GetLatestRepotResult.Found(previous),
        addOperationResult = AddOperationResult.Logged(id),
        nextId = () => scenario.id
      )

      assertEquals(ledger.logOperation(plantId, scenario.date, repot), LogOperationResult.Logged(id))
      val expected = (operation = Operation(id, plantId, scenario.date, repot), maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(refs.recordedOperations.get(), Vector(expected))

  test("should amend care without changing its identity, date, or the plant's substrate"):
    val existing   = Operation(OperationId("watering"), plantId, date, care)
    val revised    = care.copy(maybeNote = Note("Corrected note").some)
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val refs       = Refs()
    val ledger     = buildOperationLedger(refs, getOperationResult = GetOperationResult.Read(existing), updateOperationResult = editResult)

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should update substrate only when editing the latest repot"):
    val existing   = Operation(OperationId("repot"), plantId, date, repot)
    val revised    = repot.copy(maybeNote = Note("Corrected note").some)
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val newer      = existing.copy(id = OperationId("latest"), date = date.plusSeconds(60))
    val cases      = List(
      (latest = GetLatestRepotResult.Found(existing), expectedSubstrate = substrate.some),
      (latest = GetLatestRepotResult.Found(newer), expectedSubstrate = None),
      (latest = GetLatestRepotResult.NotRecorded, expectedSubstrate = None)
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val ledger = buildOperationLedger(
        refs,
        getOperationResult = GetOperationResult.Read(existing),
        getLatestRepotResult = scenario.latest,
        updateOperationResult = editResult
      )

      assertEquals(ledger.editOperation(existing.id, revised), editResult)
      val expected = (operation = existing.id, details = revised, maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(refs.updatedOperations.get(), Vector(expected))

  test("should delete care without consulting the latest repot"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val refs     = Refs()
    val ledger   = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      getLatestRepotResult = GetLatestRepotResult.ReadFailed(RuntimeException("latest repot unavailable"))
    )

    assertEquals(ledger.deleteOperation(existing.id), DeleteOperationResult.Deleted)
    assertEquals(refs.removedOperations.get(), Vector(existing.id))

  test("should prevent deleting the latest repot but allow older and orphan repots"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val newer    = existing.copy(id = OperationId("latest"), date = date.plusSeconds(60))
    val cases    = List(
      (latest = GetLatestRepotResult.Found(existing), expected = DeleteOperationResult.CannotDeleteLatestRepot, removed = Vector.empty[OperationId]),
      (latest = GetLatestRepotResult.Found(newer), expected = DeleteOperationResult.Deleted, removed = Vector(existing.id)),
      (latest = GetLatestRepotResult.NotRecorded, expected = DeleteOperationResult.Deleted, removed = Vector(existing.id))
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, getOperationResult = GetOperationResult.Read(existing), getLatestRepotResult = scenario.latest)

      assertEquals(ledger.deleteOperation(existing.id), scenario.expected)
      assertEquals(refs.removedOperations.get(), scenario.removed)

  test("should read the requested history page without changing its order, pagination, or failure"):
    val older  = Operation(OperationId("older"), plantId, date, care)
    val newer  = older.copy(id = OperationId("newer"), date = date.plusSeconds(60))
    val page   = OperationPage(operations = Vector(newer, older), hasNextPage = true)
    val window = OperationWindow(offset = 3, size = 3)

    List(GetOperationsResult.Read(page), GetOperationsResult.ReadFailed(RuntimeException("store down"))).foreach: response =>
      val ledger = buildOperationLedger(history = Map((plantId -> window) -> response))

      assertEquals(ledger.getOperations(plantId, window), response)

  test("should read the complete recorded operation date range independently of operation pages"):
    val range     = OperationDateRange.fromDates(List(date, date.plusSeconds(60)))
    val responses = List(
      GetOperationDateRangeResult.Read(range),
      GetOperationDateRangeResult.Read(OperationDateRange.Empty),
      GetOperationDateRangeResult.PlantMissing,
      GetOperationDateRangeResult.ReadFailed(RuntimeException("date read failed"))
    )
    responses.foreach: response =>
      val ledger = buildOperationLedger(dateRanges = Map(plantId -> response))

      assertEquals(ledger.getOperationDateRange(plantId), response)

  test("should record care with all selected pesticides"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val treatment  = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val id         = OperationId(buildUuid(1).toString)
    val refs       = Refs()
    val ledger     = buildOperationLedger(refs)

    val result = ledger.logOperation(plantId, date, treatment)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, date, treatment), maybePlantSubstrate = None)))

  test("should save an edit that retains an unavailable pesticide and adds an available one"):
    val retained   = PesticideId(buildUuid(13))
    val added      = PesticideId(buildUuid(17))
    val previous   = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing   = Operation(OperationId("treatment"), plantId, date, previous)
    val revised    = previous.copy(pesticides = Set(retained, added))
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val refs       = Refs()
    val ledger     = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      updateOperationResult = editResult,
      pesticideAvailability = selected => FindUnavailablePesticidesResult.Found(selected.intersect(Set(retained)))
    )

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should edit a repot note without reading the catalog for its retained archived component"):
    val existing   = Operation(OperationId("repot"), plantId, date, repot)
    val revised    = repot.copy(maybeNote = Note("Corrected note").some)
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val refs       = Refs()
    val ledger     = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      componentAvailability = _ => FindUnavailableComponentsResult.ReadFailed(RuntimeException("catalog unavailable")),
      updateOperationResult = editResult
    )

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should reject logging unavailable pesticides without recording the operation"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val selected   = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val refs       = Refs()
    val ledger = buildOperationLedger(refs, pesticideAvailability = selected => FindUnavailablePesticidesResult.Found(selected.intersect(pesticides)))

    val result = ledger.logOperation(plantId, date, selected)

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(pesticides)))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should reject logging unavailable substrate components without recording the repot"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val refs   = Refs()
    val ledger = buildOperationLedger(
      refs,
      componentAvailability = selected => FindUnavailableComponentsResult.Checked(selected.intersect(Set(unavailable)))
    )

    val result = ledger.logOperation(plantId, date, Repot(selected, maybeNote = none))

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should reject an added unavailable pesticide without rejecting the retained pesticide"):
    val retained    = PesticideId(buildUuid(13))
    val unavailable = PesticideId(buildUuid(17))
    val previous    = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing    = Operation(OperationId("treatment"), plantId, date, previous)
    val revised     = previous.copy(pesticides = Set(retained, unavailable))
    val refs        = Refs()
    val ledger      = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      pesticideAvailability = selected => FindUnavailablePesticidesResult.Found(selected.intersect(Set(retained, unavailable)))
    )

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set(unavailable))))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject an added unavailable component without rejecting the retained component"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val refs     = Refs()
    val ledger   = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      componentAvailability = selected => FindUnavailableComponentsResult.Checked(selected.intersect(Set(perliteId, unavailable)))
    )

    val result = ledger.editOperation(existing.id, Repot(selected, maybeNote = none))

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject invalid care actions before logging or editing"):
    val existing    = Operation(OperationId("watering"), plantId, date, care)
    val invalidCare = List(
      Care(actions = Set(Watered), pesticides = Set(PesticideId(buildUuid(13))), moisture = Wet, maybeNote = none),
      Care(actions = Set(NoAction, Watered), pesticides = Set.empty, moisture = Wet, maybeNote = none)
    )
    invalidCare.foreach: details =>
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, getOperationResult = GetOperationResult.Read(existing))
      val error  = InvalidOperationReferences.InvalidCareActions

      assertEquals(ledger.logOperation(plantId, date, details), LogOperationResult.InvalidReferences(error))
      assertEquals(ledger.editOperation(existing.id, details), EditOperationResult.InvalidReferences(error))
      assertEquals(refs.recordedOperations.get(), Vector.empty)
      assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject new care and repots for an archived plant without recording history"):
    val details       = PlantDetails(Species("Ficus"), maybeNickname = none, Location("Office"), substrate, PlantStatus.Archived)
    val archivedPlant = Plant(plantId, details, registeredAt = Instant.EPOCH)
    val refs          = Refs()
    val ledger        = buildOperationLedger(refs, plantReadResult = ReadPlantResult.Found(archivedPlant))

    assertEquals(ledger.logOperation(plantId, date, care), LogOperationResult.PlantArchived)
    assertEquals(ledger.logOperation(plantId, date, repot), LogOperationResult.PlantArchived)
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should preserve missing and unreadable plant outcomes without recording an operation"):
    val failure = RuntimeException("plant unavailable")
    val cases   = List(
      (response = ReadPlantResult.RecordMissing, expected = LogOperationResult.PlantMissing),
      (response = ReadPlantResult.ReadFailed(failure), expected = LogOperationResult.LoggingFailed(failure))
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, plantReadResult = scenario.response)

      assertEquals(ledger.logOperation(plantId, date, care), scenario.expected)
      assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should preserve catalog read failures when logging care, logging repots, or editing care"):
    val failure  = RuntimeException("catalog unavailable")
    val selected = care.copy(actions = Set(Pesticide), pesticides = Set(PesticideId(buildUuid(13))))
    val existing = Operation(OperationId("treatment"), plantId, date, care)
    val refs     = Refs()
    val ledger   = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      componentAvailability = _ => FindUnavailableComponentsResult.ReadFailed(failure),
      pesticideAvailability = _ => FindUnavailablePesticidesResult.Failure(failure)
    )

    assertEquals(ledger.logOperation(plantId, date, selected), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.logOperation(plantId, date, repot), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.editOperation(existing.id, selected), EditOperationResult.EditFailed(failure))
    assertEquals(refs.recordedOperations.get(), Vector.empty)
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject missing, unreadable, and type-changing edits before writing"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val failure  = RuntimeException("store down")
    val cases: List[(response: GetOperationResult, details: OperationDetails, expected: EditOperationResult)] = List(
      (response = GetOperationResult.Read(existing), details = repot, expected = EditOperationResult.OperationTypeMismatch),
      (response = GetOperationResult.RecordMissing, details = care, expected = EditOperationResult.OperationMissing),
      (response = GetOperationResult.ReadFailed(failure), details = care, expected = EditOperationResult.EditFailed(failure))
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, getOperationResult = scenario.response)

      assertEquals(ledger.editOperation(existing.id, scenario.details), scenario.expected)
      assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should preserve missing and failed outcomes from the operation update"):
    val existing     = Operation(OperationId("watering"), plantId, date, care)
    val expectedCall = (operation = existing.id, details = care, maybePlantSubstrate = None)
    List(EditOperationResult.OperationMissing, EditOperationResult.EditFailed(RuntimeException("write failed"))).foreach: response =>
      val refs   = Refs()
      val ledger =
        buildOperationLedger(refs, getOperationResult = GetOperationResult.Read(existing), updateOperationResult = response)

      assertEquals(ledger.editOperation(existing.id, care), response)
      assertEquals(refs.updatedOperations.get(), Vector(expectedCall))

  test("should preserve missing, unreadable, and failed-delete outcomes"):
    val existing    = Operation(OperationId("watering"), plantId, date, care)
    val readError   = RuntimeException("store down")
    val writeError  = RuntimeException("remove failed")
    val readResult  = GetOperationResult.ReadFailed(readError)
    val failedRead  = DeleteOperationResult.DeleteFailed(readError)
    val failedWrite = DeleteOperationResult.DeleteFailed(writeError)
    val cases       = List(
      (read = GetOperationResult.RecordMissing, remove = RemoveOperationResult.Removed, expected = DeleteOperationResult.OperationMissing),
      (read = readResult, remove = RemoveOperationResult.Removed, expected = failedRead),
      (read = GetOperationResult.Read(existing), remove = RemoveOperationResult.OperationMissing, expected = DeleteOperationResult.OperationMissing),
      (read = GetOperationResult.Read(existing), remove = RemoveOperationResult.RemoveFailed(writeError), expected = failedWrite)
    )
    cases.foreach: scenario =>
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, getOperationResult = scenario.read, removeOperationResult = scenario.remove)

      assertEquals(ledger.deleteOperation(existing.id), scenario.expected)
      val expectedCalls = scenario.read match
        case GetOperationResult.Read(_) => Vector(existing.id)
        case _                          => Vector.empty
      assertEquals(refs.removedOperations.get(), expectedCalls)

  test("should neither write nor delete a repot when the latest repot cannot be read"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val failure  = RuntimeException("latest repot unavailable")
    val refs     = Refs()
    val ledger   = buildOperationLedger(
      refs,
      getOperationResult = GetOperationResult.Read(existing),
      getLatestRepotResult = GetLatestRepotResult.ReadFailed(failure)
    )

    assertEquals(ledger.logOperation(plantId, date, repot), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.editOperation(existing.id, repot), EditOperationResult.EditFailed(failure))
    assertEquals(ledger.deleteOperation(existing.id), DeleteOperationResult.DeleteFailed(failure))
    assertEquals(refs.recordedOperations.get(), Vector.empty)
    assertEquals(refs.updatedOperations.get(), Vector.empty)
    assertEquals(refs.removedOperations.get(), Vector.empty)

  test("should finish concurrent operation logs one at a time"):
    val firstOperation  = Operation(OperationId(buildUuid(1).toString), plantId, date, care)
    val secondOperation = Operation(OperationId(buildUuid(2).toString), plantId, date.plusNanos(1), care)
    val firstIdCall     = CountDownLatch(1)
    val releaseFirst    = CountDownLatch(1)
    val secondIdCall    = CountDownLatch(1)
    val idCalls         = AtomicInteger()
    val refs            = Refs()
    val nextId          = () =>
      idCalls.incrementAndGet() match
        case 1 =>
          firstIdCall.countDown()
          releaseFirst.await()
          buildUuid(1)
        case _ =>
          secondIdCall.countDown()
          buildUuid(2)
    val ledger = buildOperationLedger(refs, nextId = nextId)

    val firstThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(plantId, date, care)
    assert(firstIdCall.await(1, SECONDS))
    val secondThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(plantId, date.plusNanos(1), care)
    val overtook = secondIdCall.await(100, MILLISECONDS)
    releaseFirst.countDown()
    firstThread.join()
    secondThread.join()

    assertEquals(overtook, false)
    val expected = Vector((operation = firstOperation, maybePlantSubstrate = None), (operation = secondOperation, maybePlantSubstrate = None))
    assertEquals(refs.recordedOperations.get(), expected)

  final private case class Refs():
    val recordedOperations: AtomicReference[Vector[(operation: Operation, maybePlantSubstrate: Option[Substrate])]] = AtomicReference(Vector.empty)
    val updatedOperations: AtomicReference[Vector[(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate])]] =
      AtomicReference(Vector.empty)
    val removedOperations: AtomicReference[Vector[OperationId]] = AtomicReference(Vector.empty)

  private def buildOperationLedger(
      refs: Refs = Refs(),
      plantReadResult: ReadPlantResult = ReadPlantResult.Found(activePlant),
      history: Map[(PlantId, OperationWindow), GetOperationsResult] = Map.empty,
      dateRanges: Map[PlantId, GetOperationDateRangeResult] = Map.empty,
      getLatestRepotResult: GetLatestRepotResult = GetLatestRepotResult.NotRecorded,
      getOperationResult: GetOperationResult = GetOperationResult.RecordMissing,
      addOperationResult: AddOperationResult = AddOperationResult.Logged(OperationId(buildUuid(1).toString)),
      updateOperationResult: EditOperationResult = EditOperationResult.OperationMissing,
      removeOperationResult: RemoveOperationResult = RemoveOperationResult.Removed,
      componentAvailability: Set[SubstrateComponentId] => FindUnavailableComponentsResult =
        _ => FindUnavailableComponentsResult.Checked(Set.empty),
      pesticideAvailability: Set[PesticideId] => FindUnavailablePesticidesResult = _ => FindUnavailablePesticidesResult.Found(Set.empty),
      nextId: () => UUID = () => buildUuid(1)
  ) =
    val plantStore = new PlantStore:
      override def add(plant: Plant): AddPlantResult           = fail("operations must not add plants")
      override def list(status: PlantStatus): ListPlantsResult = fail("operations must not list plants")
      override def countArchived: CountArchivedPlantsResult    = fail("operations must not count plants")
      override def read(plant: PlantId): ReadPlantResult       = plantReadResult
      override def update(plant: Plant): UpdatePlantResult     = fail("operations must not update plants")
    val store = new OperationStore:
      override def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult =
        history.getOrElse(plant -> window, fail("no history for the requested window"))
      override def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult =
        dateRanges.getOrElse(plant, fail("no date range for the requested plant"))
      override def getLatestRepot(plant: PlantId): GetLatestRepotResult                                           = getLatestRepotResult
      override def getOperation(operation: OperationId): GetOperationResult                                       = getOperationResult
      override def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult =
        val call = (operation = operation, maybePlantSubstrate = maybePlantSubstrate)
        refs.recordedOperations.updateAndGet(_.appended(call)).pipe(_ => addOperationResult)
      override def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult =
        refs.updatedOperations.updateAndGet(_.appended((operation = operation, details = details, maybePlantSubstrate = maybePlantSubstrate)))
          .pipe(_ => updateOperationResult)
      override def removeOperation(operation: OperationId): RemoveOperationResult =
        refs.removedOperations.updateAndGet(_ :+ operation).pipe(_ => removeOperationResult)
    val substrateCatalog = new SubstrateCatalog:
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        componentAvailability(selected)
      override def getSubstrateComponents: GetSubstrateComponentsResult = fail("operations must not list substrate components")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        fail("operations must not write substrate components")
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("operations must not edit substrate components")
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        fail("operations must not archive substrate components")
      override def getSubstrateMixes: GetSubstrateMixesResult = fail("operations must not read substrate mixes")
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("operations must not write substrate mixes")
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult = fail("operations must not delete substrate mixes")
    val pesticideCatalog = new PesticideCatalog:
      override def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
        pesticideAvailability(selected)
      override def list: ListPesticidesResult                                        = fail("operations must not list pesticides")
      override def add(data: PesticideData): AddPesticideResult                      = fail("operations must not write pesticides")
      override def edit(id: PesticideId, data: PesticideData): ChangePesticideResult = fail("operations must not edit pesticides")
      override def archive(id: PesticideId): ChangePesticideResult                   = fail("operations must not archive pesticides")
    given OperationLedgerMetricsApi with
      def incrementAction(kind: ActionType): Unit                            = ()
      def incrementRepot(plant: PlantId): Unit                               = ()
      def incrementMoisture(level: MoistureLevel): Unit                      = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit = ()
      def incrementPesticide(pesticide: PesticideId): Unit                   = ()
    OperationLedger.make(using store, plantStore, substrateCatalog, pesticideCatalog, () => nextId(), ExclusiveLock.make())
