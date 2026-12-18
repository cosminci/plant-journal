package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.operations.ActionType.{NoAction, Pesticide, Watered}
import gardening.domain.operations.MoistureLevel.Wet
import gardening.domain.operations.OperationDetails.{Care, Repot}
import gardening.ports.OperationHistoryReader.*
import gardening.ports.OperationStore.*
import gardening.ports.{OperationHistoryReader, OperationLedgerMetricsApi, OperationStore}
import gardening.usecases.OperationLedger.{DeleteOperationResult, LogOperationResult}
import gardening.usecases.PesticideReader.FindUnavailablePesticidesResult
import gardening.usecases.SubstrateComponentReader.FindUnavailableComponentsResult
import io.github.iltotore.iron.autoRefine

import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.{MILLISECONDS, SECONDS}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class OperationLedgerComponentTest extends munit.FunSuite with TestImplicits:

  test("should log care at the caller's instant without changing the plant's substrate"):
    val plantId    = PlantId("ficus")
    val care       = Care(actions = Set(Watered), pesticides = Set.empty, moisture = Wet, maybeNote = Note("Leaves curling").some)
    val recordedAt = Instant.parse("2026-01-01T10:02:00Z")
    val id         = OperationId(buildUuid(1).toString)
    val store      = ScriptedOperationStore()
    val ledger     = buildOperationLedger(store)

    val result = ledger.logOperation(plantId, recordedAt, care)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(store.added.get(), Vector((operation = Operation(id, plantId, recordedAt, care), maybePlantSubstrate = None)))

  private val plantId   = PlantId("ficus")
  private val date      = Instant.parse("2026-01-01T10:00:00Z")
  private val care      = Care(actions = Set(Watered), pesticides = Set.empty, moisture = Wet, maybeNote = Note("Leaves curling").some)
  private val perliteId = SubstrateComponentId(buildUuid(3))
  private val substrate = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid substrate"))
  private val repot     = Repot(substrate, maybeNote = none[Note])

  test("should update substrate when logging the plant's first repot"):
    val store  = ScriptedOperationStore()
    val ledger = buildOperationLedger(store)

    val result = ledger.logOperation(plantId, date, repot)

    val id = OperationId(buildUuid(1).toString)
    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(store.added.get(), Vector((operation = Operation(id, plantId, date, repot), maybePlantSubstrate = substrate.some)))

  test("should order logged repots by date then id before updating substrate"):
    val id    = OperationId(buildUuid(1).toString)
    val cases = List(
      (previousId = buildUuid(0), date = date.minusNanos(1), expectedSubstrate = None),
      (previousId = buildUuid(2), date = date, expectedSubstrate = None),
      (previousId = buildUuid(1), date = date, expectedSubstrate = substrate.some),
      (previousId = buildUuid(0), date = date, expectedSubstrate = substrate.some),
      (previousId = buildUuid(2), date = date.plusNanos(1), expectedSubstrate = substrate.some)
    )
    cases.foreach: scenario =>
      val previous = Operation(OperationId(scenario.previousId.toString), plantId, date, repot)
      val store    = ScriptedOperationStore(latestRepot = GetLatestRepotResult.Found(previous), addition = AddOperationResult.Logged(id))
      val ledger   = buildOperationLedger(store)

      assertEquals(ledger.logOperation(plantId, scenario.date, repot), LogOperationResult.Logged(id))
      val expected = (operation = Operation(id, plantId, scenario.date, repot), maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(store.added.get(), Vector(expected))

  test("should amend care without changing its identity, date, or the plant's substrate"):
    val existing   = Operation(OperationId("watering"), plantId, date, care)
    val revised    = care.copy(maybeNote = Note("Corrected note").some)
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val store      = ScriptedOperationStore(stored = GetOperationResult.Read(existing), revision = editResult)
    val ledger     = buildOperationLedger(store)

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(store.updated.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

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
      val store  = ScriptedOperationStore(stored = GetOperationResult.Read(existing), latestRepot = scenario.latest, revision = editResult)
      val ledger = buildOperationLedger(store)

      assertEquals(ledger.editOperation(existing.id, revised), editResult)
      val expected = (operation = existing.id, details = revised, maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(store.updated.get(), Vector(expected))

  test("should delete care without consulting the latest repot"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val store    = ScriptedOperationStore(
      stored = GetOperationResult.Read(existing),
      latestRepot = GetLatestRepotResult.ReadFailed(RuntimeException("latest repot unavailable"))
    )
    val ledger = buildOperationLedger(store)

    assertEquals(ledger.deleteOperation(existing.id), DeleteOperationResult.Deleted)
    assertEquals(store.removed.get(), Vector(existing.id))

  test("should prevent deleting the latest repot but allow older and orphan repots"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val newer    = existing.copy(id = OperationId("latest"), date = date.plusSeconds(60))
    val cases    = List(
      (latest = GetLatestRepotResult.Found(existing), expected = DeleteOperationResult.CannotDeleteLatestRepot, removed = Vector.empty[OperationId]),
      (latest = GetLatestRepotResult.Found(newer), expected = DeleteOperationResult.Deleted, removed = Vector(existing.id)),
      (latest = GetLatestRepotResult.NotRecorded, expected = DeleteOperationResult.Deleted, removed = Vector(existing.id))
    )
    cases.foreach: scenario =>
      val store  = ScriptedOperationStore(stored = GetOperationResult.Read(existing), latestRepot = scenario.latest)
      val ledger = buildOperationLedger(store)

      assertEquals(ledger.deleteOperation(existing.id), scenario.expected)
      assertEquals(store.removed.get(), scenario.removed)

  test("should read the requested history page without changing its order, pagination, or failure"):
    val older  = Operation(OperationId("older"), plantId, date, care)
    val newer  = older.copy(id = OperationId("newer"), date = date.plusSeconds(60))
    val page   = OperationPage(operations = Vector(newer, older), hasNextPage = true)
    val window = OperationWindow(offset = 3, size = 3)

    List(GetOperationsResult.Read(page), GetOperationsResult.ReadFailed(RuntimeException("store down"))).foreach: response =>
      val ledger = buildOperationLedger(history = ScriptedOperationHistoryReader(pages = Map((plantId -> window) -> response)))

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
      val ledger = buildOperationLedger(history = ScriptedOperationHistoryReader(ranges = Map(plantId -> response)))

      assertEquals(ledger.getOperationDateRange(plantId), response)

  test("should record care with all selected pesticides"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val treatment  = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val id         = OperationId(buildUuid(1).toString)
    val store      = ScriptedOperationStore()
    val ledger     = buildOperationLedger(store)

    val result = ledger.logOperation(plantId, date, treatment)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(store.added.get(), Vector((operation = Operation(id, plantId, date, treatment), maybePlantSubstrate = None)))

  test("should save an edit that retains an unavailable pesticide and adds an available one"):
    val retained   = PesticideId(buildUuid(13))
    val added      = PesticideId(buildUuid(17))
    val previous   = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing   = Operation(OperationId("treatment"), plantId, date, previous)
    val revised    = previous.copy(pesticides = Set(retained, added))
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val store      = ScriptedOperationStore(stored = GetOperationResult.Read(existing), revision = editResult)
    val ledger     = buildOperationLedger(
      store,
      pesticideAvailability = selected => FindUnavailablePesticidesResult.Checked(selected.intersect(Set(retained)))
    )

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(store.updated.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should edit a repot note without reading the catalog for its retained archived component"):
    val existing   = Operation(OperationId("repot"), plantId, date, repot)
    val revised    = repot.copy(maybeNote = Note("Corrected note").some)
    val editResult = EditOperationResult.Edited(existing.copy(details = revised))
    val store      = ScriptedOperationStore(stored = GetOperationResult.Read(existing), revision = editResult)
    val ledger     = buildOperationLedger(
      store,
      componentAvailability = _ => FindUnavailableComponentsResult.ReadFailed(RuntimeException("catalog unavailable"))
    )

    assertEquals(ledger.editOperation(existing.id, revised), editResult)
    assertEquals(store.updated.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should reject logging unavailable pesticides without recording the operation"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val selected   = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val store      = ScriptedOperationStore()
    val ledger     =
      buildOperationLedger(store, pesticideAvailability = selected => FindUnavailablePesticidesResult.Checked(selected.intersect(pesticides)))

    val result = ledger.logOperation(plantId, date, selected)

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(pesticides)))
    assertEquals(store.added.get(), Vector.empty)

  test("should reject logging unavailable substrate components without recording the repot"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val store  = ScriptedOperationStore()
    val ledger =
      buildOperationLedger(store, componentAvailability = selected => FindUnavailableComponentsResult.Checked(selected.intersect(Set(unavailable))))

    val result = ledger.logOperation(plantId, date, Repot(selected, maybeNote = none[Note]))

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(store.added.get(), Vector.empty)

  test("should reject an added unavailable pesticide without rejecting the retained pesticide"):
    val retained    = PesticideId(buildUuid(13))
    val unavailable = PesticideId(buildUuid(17))
    val previous    = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing    = Operation(OperationId("treatment"), plantId, date, previous)
    val revised     = previous.copy(pesticides = Set(retained, unavailable))
    val store       = ScriptedOperationStore(stored = GetOperationResult.Read(existing))
    val ledger      = buildOperationLedger(
      store,
      pesticideAvailability = selected => FindUnavailablePesticidesResult.Checked(selected.intersect(Set(retained, unavailable)))
    )

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set(unavailable))))
    assertEquals(store.updated.get(), Vector.empty)

  test("should reject an added unavailable component without rejecting the retained component"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val store    = ScriptedOperationStore(stored = GetOperationResult.Read(existing))
    val ledger   = buildOperationLedger(
      store,
      componentAvailability = selected => FindUnavailableComponentsResult.Checked(selected.intersect(Set(perliteId, unavailable)))
    )

    val result = ledger.editOperation(existing.id, Repot(selected, maybeNote = none[Note]))

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(store.updated.get(), Vector.empty)

  test("should reject invalid care actions before logging or editing"):
    val existing    = Operation(OperationId("watering"), plantId, date, care)
    val invalidCare = List(
      Care(actions = Set(Watered), pesticides = Set(PesticideId(buildUuid(13))), moisture = Wet, maybeNote = none[Note]),
      Care(actions = Set(NoAction, Watered), pesticides = Set.empty, moisture = Wet, maybeNote = none[Note])
    )
    invalidCare.foreach: details =>
      val store  = ScriptedOperationStore(stored = GetOperationResult.Read(existing))
      val ledger = buildOperationLedger(store)
      val error  = InvalidOperationReferences.InvalidCareActions

      assertEquals(ledger.logOperation(plantId, date, details), LogOperationResult.InvalidReferences(error))
      assertEquals(ledger.editOperation(existing.id, details), EditOperationResult.InvalidReferences(error))
      assertEquals(store.added.get(), Vector.empty)
      assertEquals(store.updated.get(), Vector.empty)

  test("should report a missing or archived plant from the store as a log outcome"):
    val cases = List(
      (response = AddOperationResult.PlantMissing, expected = LogOperationResult.PlantMissing),
      (response = AddOperationResult.PlantArchived, expected = LogOperationResult.PlantArchived)
    )
    cases.foreach: scenario =>
      val store  = ScriptedOperationStore(addition = scenario.response)
      val ledger = buildOperationLedger(store)

      assertEquals(ledger.logOperation(plantId, date, care), scenario.expected)

  test("should preserve catalog read failures when logging care, logging repots, or editing care"):
    val failure  = RuntimeException("catalog unavailable")
    val selected = care.copy(actions = Set(Pesticide), pesticides = Set(PesticideId(buildUuid(13))))
    val existing = Operation(OperationId("treatment"), plantId, date, care)
    val store    = ScriptedOperationStore(stored = GetOperationResult.Read(existing))
    val ledger   = buildOperationLedger(
      store,
      componentAvailability = _ => FindUnavailableComponentsResult.ReadFailed(failure),
      pesticideAvailability = _ => FindUnavailablePesticidesResult.ReadFailed(failure)
    )

    assertEquals(ledger.logOperation(plantId, date, selected), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.logOperation(plantId, date, repot), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.editOperation(existing.id, selected), EditOperationResult.EditFailed(failure))
    assertEquals(store.added.get(), Vector.empty)
    assertEquals(store.updated.get(), Vector.empty)

  test("should reject missing, unreadable, and type-changing edits before writing"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val failure  = RuntimeException("store down")
    val cases: List[(response: GetOperationResult, details: OperationDetails, expected: EditOperationResult)] = List(
      (response = GetOperationResult.Read(existing), details = repot, expected = EditOperationResult.OperationTypeMismatch),
      (response = GetOperationResult.RecordMissing, details = care, expected = EditOperationResult.OperationMissing),
      (response = GetOperationResult.ReadFailed(failure), details = care, expected = EditOperationResult.EditFailed(failure))
    )
    cases.foreach: scenario =>
      val store  = ScriptedOperationStore(stored = scenario.response)
      val ledger = buildOperationLedger(store)

      assertEquals(ledger.editOperation(existing.id, scenario.details), scenario.expected)
      assertEquals(store.updated.get(), Vector.empty)

  test("should preserve missing and failed outcomes from the operation update"):
    val existing     = Operation(OperationId("watering"), plantId, date, care)
    val expectedCall = (operation = existing.id, details = care, maybePlantSubstrate = None)
    List(EditOperationResult.OperationMissing, EditOperationResult.EditFailed(RuntimeException("write failed"))).foreach: response =>
      val store  = ScriptedOperationStore(stored = GetOperationResult.Read(existing), revision = response)
      val ledger =
        buildOperationLedger(store)

      assertEquals(ledger.editOperation(existing.id, care), response)
      assertEquals(store.updated.get(), Vector(expectedCall))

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
      val store  = ScriptedOperationStore(stored = scenario.read, removal = scenario.remove)
      val ledger = buildOperationLedger(store)

      assertEquals(ledger.deleteOperation(existing.id), scenario.expected)
      val expectedCalls = scenario.read match
        case GetOperationResult.Read(_) => Vector(existing.id)
        case _                          => Vector.empty[OperationId]
      assertEquals(store.removed.get(), expectedCalls)

  test("should neither write nor delete a repot when the latest repot cannot be read"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val failure  = RuntimeException("latest repot unavailable")
    val store    = ScriptedOperationStore(stored = GetOperationResult.Read(existing), latestRepot = GetLatestRepotResult.ReadFailed(failure))
    val ledger   = buildOperationLedger(store)

    assertEquals(ledger.logOperation(plantId, date, repot), LogOperationResult.LoggingFailed(failure))
    assertEquals(ledger.editOperation(existing.id, repot), EditOperationResult.EditFailed(failure))
    assertEquals(ledger.deleteOperation(existing.id), DeleteOperationResult.DeleteFailed(failure))
    assertEquals(store.added.get(), Vector.empty)
    assertEquals(store.updated.get(), Vector.empty)
    assertEquals(store.removed.get(), Vector.empty)

  test("should finish concurrent operation logs one at a time"):
    val id                    = OperationId(buildUuid(1).toString)
    val firstOperation        = Operation(id, plantId, date, repot)
    val secondOperation       = Operation(id, plantId, date.plusNanos(1), repot)
    val firstCheck            = CountDownLatch(1)
    val releaseFirst          = CountDownLatch(1)
    val secondCheck           = CountDownLatch(1)
    val checks                = AtomicInteger()
    val store                 = ScriptedOperationStore()
    val componentAvailability = (_: Set[SubstrateComponentId]) =>
      checks.incrementAndGet() match
        case 1 =>
          firstCheck.countDown()
          releaseFirst.await()
        case _ => secondCheck.countDown()
      FindUnavailableComponentsResult.Checked(Set.empty)
    val ledger = buildOperationLedger(store, componentAvailability = componentAvailability)

    val firstThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(plantId, date, repot)
    assert(firstCheck.await(1, SECONDS))
    val secondThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(plantId, date.plusNanos(1), repot)
    val overtook = secondCheck.await(100, MILLISECONDS)
    releaseFirst.countDown()
    firstThread.join()
    secondThread.join()

    assertEquals(overtook, false)
    val expected =
      Vector((operation = firstOperation, maybePlantSubstrate = substrate.some), (operation = secondOperation, maybePlantSubstrate = substrate.some))
    assertEquals(store.added.get(), expected)

  final private class ScriptedOperationStore(
      latestRepot: GetLatestRepotResult = GetLatestRepotResult.NotRecorded,
      stored: GetOperationResult = GetOperationResult.RecordMissing,
      addition: AddOperationResult = AddOperationResult.Logged(OperationId(buildUuid(1).toString)),
      revision: EditOperationResult = EditOperationResult.OperationMissing,
      removal: RemoveOperationResult = RemoveOperationResult.Removed
  ) extends OperationStore:
    val added   = AtomicReference(Vector.empty[(operation: Operation, maybePlantSubstrate: Option[Substrate])])
    val updated = AtomicReference(Vector.empty[(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate])])
    val removed = AtomicReference(Vector.empty[OperationId])

    def getLatestRepot(plant: PlantId): GetLatestRepotResult                                           = latestRepot
    def getOperation(operation: OperationId): GetOperationResult                                       = stored
    def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult =
      added.updateAndGet(_.appended((operation = operation, maybePlantSubstrate = maybePlantSubstrate))).pipe(_ => addition)
    def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult =
      updated.updateAndGet(_.appended((operation = operation, details = details, maybePlantSubstrate = maybePlantSubstrate))).pipe(_ => revision)
    def removeOperation(operation: OperationId): RemoveOperationResult = removed.updateAndGet(_ :+ operation).pipe(_ => removal)

  final private class ScriptedOperationHistoryReader(
      pages: Map[(PlantId, OperationWindow), GetOperationsResult] = Map.empty,
      ranges: Map[PlantId, GetOperationDateRangeResult] = Map.empty
  ) extends OperationHistoryReader:
    def list(plant: PlantId, window: OperationWindow): GetOperationsResult =
      pages.getOrElse(plant -> window, fail("no history for the requested window"))
    def dateRange(plant: PlantId): GetOperationDateRangeResult = ranges.getOrElse(plant, fail("no date range for the requested plant"))

  private def buildOperationLedger(
      store: OperationStore = ScriptedOperationStore(),
      history: OperationHistoryReader = ScriptedOperationHistoryReader(),
      componentAvailability: Set[SubstrateComponentId] => FindUnavailableComponentsResult = _ => FindUnavailableComponentsResult.Checked(Set.empty),
      pesticideAvailability: Set[PesticideId] => FindUnavailablePesticidesResult = _ => FindUnavailablePesticidesResult.Checked(Set.empty)
  ) =
    val components: SubstrateComponentReader^ = componentAvailability(_)
    val pesticides: PesticideReader^          = pesticideAvailability(_)
    given OperationLedgerMetricsApi with
      def incrementAction(kind: ActionType): Unit                            = ()
      def incrementRepot(plant: PlantId): Unit                               = ()
      def incrementMoisture(level: MoistureLevel): Unit                      = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit = ()
      def incrementPesticide(pesticide: PesticideId): Unit                   = ()
    OperationLedger.make(using store, history, components, pesticides, () => buildUuid(1))
