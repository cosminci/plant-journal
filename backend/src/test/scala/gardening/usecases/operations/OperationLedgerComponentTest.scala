package gardening.usecases.operations

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.operations.ActionType.{NoAction, Pesticide, Watered}
import gardening.domain.operations.MoistureLevel.Wet
import gardening.domain.operations.OperationDetails.{Care, Repot}
import gardening.usecases.operations.OperationHistoryReader.*
import gardening.usecases.operations.OperationLedger.{DeleteOperationResult, LogOperationResult}
import gardening.usecases.operations.OperationStore.*
import gardening.usecases.operations.{OperationHistoryReader, OperationLedgerMetricsApi, OperationStore}
import gardening.usecases.pesticides.PesticideReader
import gardening.usecases.pesticides.PesticideReader.FindUnavailablePesticidesResult
import gardening.usecases.substrates.SubstrateComponentReader
import gardening.usecases.substrates.SubstrateComponentReader.FindUnavailableComponentsResult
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
    val refs       = Refs()
    val store      = OperationReplies(addOperation = AddOperationResult.Logged(id))
    val ledger     = buildOperationLedger(refs, store)(using () => buildUuid(1))

    val result = ledger.logOperation(plantId, recordedAt, care)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, recordedAt, care), maybePlantSubstrate = None)))

  private val plantId   = PlantId("ficus")
  private val date      = Instant.parse("2026-01-01T10:00:00Z")
  private val care      = Care(actions = Set(Watered), pesticides = Set.empty, moisture = Wet, maybeNote = Note("Leaves curling").some)
  private val perliteId = SubstrateComponentId(buildUuid(3))
  private val substrate = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid substrate"))
  private val repot     = Repot(substrate, maybeNote = none[Note])

  private given IdGenerator = () => buildUuid(1)

  private val perliteAvailable = Map(Set(perliteId) -> (() => FindUnavailableComponentsResult.Checked(Set.empty)))

  test("should update substrate when logging the plant's first repot"):
    val id     = OperationId(buildUuid(1).toString)
    val refs   = Refs()
    val store  = OperationReplies(getLatestRepot = Map(plantId -> GetLatestRepotResult.NotRecorded), addOperation = AddOperationResult.Logged(id))
    val ledger = buildOperationLedger(refs, store, componentChecks = perliteAvailable)

    val result = ledger.logOperation(plantId, date, repot)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, date, repot), maybePlantSubstrate = substrate.some)))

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
      val refs     = Refs()
      val store    =
        OperationReplies(getLatestRepot = Map(plantId -> GetLatestRepotResult.Found(previous)), addOperation = AddOperationResult.Logged(id))
      val ledger = buildOperationLedger(refs, store, componentChecks = perliteAvailable)

      val logResult = ledger.logOperation(plantId, scenario.date, repot)

      assertEquals(logResult, LogOperationResult.Logged(id))
      val expected = (operation = Operation(id, plantId, scenario.date, repot), maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(refs.recordedOperations.get(), Vector(expected))

  test("should amend care without changing its identity, date, or the plant's substrate"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val revised  = care.copy(maybeNote = Note("Corrected note").some)
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val refs     = Refs()
    val store    = OperationReplies(getOperation = GetOperationResult.Read(existing), updateOperation = edited)
    val ledger   = buildOperationLedger(refs, store)

    val editResult = ledger.editOperation(existing.id, revised)

    assertEquals(editResult, edited)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should update substrate only when editing the latest repot"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val revised  = repot.copy(maybeNote = Note("Corrected note").some)
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val newer    = existing.copy(id = OperationId("latest"), date = date.plusSeconds(60))
    val cases    = List(
      (latest = GetLatestRepotResult.Found(existing), expectedSubstrate = substrate.some),
      (latest = GetLatestRepotResult.Found(newer), expectedSubstrate = None),
      (latest = GetLatestRepotResult.NotRecorded, expectedSubstrate = None)
    )
    cases.foreach: scenario =>
      val refs  = Refs()
      val store =
        OperationReplies(getOperation = GetOperationResult.Read(existing), getLatestRepot = Map(plantId -> scenario.latest), updateOperation = edited)
      val ledger = buildOperationLedger(refs, store)

      val editResult = ledger.editOperation(existing.id, revised)

      assertEquals(editResult, edited)
      val expected = (operation = existing.id, details = revised, maybePlantSubstrate = scenario.expectedSubstrate)
      assertEquals(refs.updatedOperations.get(), Vector(expected))

  test("should delete care without consulting the latest repot"):
    val existing = Operation(OperationId("watering"), plantId, date, care)
    val refs     = Refs()
    val store    = OperationReplies(getOperation = GetOperationResult.Read(existing), removeOperation = RemoveOperationResult.Removed)
    val ledger   = buildOperationLedger(refs, store)

    val deleteResult = ledger.deleteOperation(existing.id)

    assertEquals(deleteResult, DeleteOperationResult.Deleted)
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
      val refs  = Refs()
      val store =
        OperationReplies(
          getOperation = GetOperationResult.Read(existing),
          getLatestRepot = Map(plantId -> scenario.latest),
          removeOperation = RemoveOperationResult.Removed
        )
      val ledger = buildOperationLedger(refs, store)

      val deleteResult = ledger.deleteOperation(existing.id)

      assertEquals(deleteResult, scenario.expected)
      assertEquals(refs.removedOperations.get(), scenario.removed)

  test("should read the requested history page without changing its order, pagination, or failure"):
    val older  = Operation(OperationId("older"), plantId, date, care)
    val newer  = older.copy(id = OperationId("newer"), date = date.plusSeconds(60))
    val page   = OperationPage(operations = Vector(newer, older), hasNextPage = true)
    val window = OperationWindow(offset = 3, size = 3)

    List(GetOperationsResult.Read(page), GetOperationsResult.ReadFailed(RuntimeException("store down"))).foreach: response =>
      val ledger = buildOperationLedger(history = HistoryReplies(list = Map((plantId -> window) -> response)))

      val pageResult = ledger.getOperations(plantId, window)

      assertEquals(pageResult, response)

  test("should read the complete recorded operation date range independently of operation pages"):
    val range     = OperationDateRange.fromDates(List(date, date.plusSeconds(60)))
    val responses = List(
      GetOperationDateRangeResult.Read(range),
      GetOperationDateRangeResult.Read(OperationDateRange.Empty),
      GetOperationDateRangeResult.PlantMissing,
      GetOperationDateRangeResult.ReadFailed(RuntimeException("date read failed"))
    )
    responses.foreach: response =>
      val ledger = buildOperationLedger(history = HistoryReplies(dateRange = Map(plantId -> response)))

      val rangeResult = ledger.getOperationDateRange(plantId)

      assertEquals(rangeResult, response)

  test("should record care with all selected pesticides"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val treatment  = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val id         = OperationId(buildUuid(1).toString)
    val refs       = Refs()
    val store      = OperationReplies(addOperation = AddOperationResult.Logged(id))
    val ledger     = buildOperationLedger(refs, store, pesticideChecks = Map(pesticides -> FindUnavailablePesticidesResult.Checked(Set.empty)))

    val result = ledger.logOperation(plantId, date, treatment)

    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, date, treatment), maybePlantSubstrate = None)))

  test("should save an edit that retains an unavailable pesticide and adds an available one"):
    val retained = PesticideId(buildUuid(13))
    val added    = PesticideId(buildUuid(17))
    val previous = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing = Operation(OperationId("treatment"), plantId, date, previous)
    val revised  = previous.copy(pesticides = Set(retained, added))
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val refs     = Refs()
    val store    = OperationReplies(getOperation = GetOperationResult.Read(existing), updateOperation = edited)
    val ledger   = buildOperationLedger(refs, store, pesticideChecks = Map(Set(added) -> FindUnavailablePesticidesResult.Checked(Set.empty)))

    val editResult = ledger.editOperation(existing.id, revised)

    assertEquals(editResult, edited)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should edit a repot note without reading the catalog for its retained archived component"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val revised  = repot.copy(maybeNote = Note("Corrected note").some)
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val refs     = Refs()
    val store    = OperationReplies(
      getLatestRepot = Map(plantId -> GetLatestRepotResult.NotRecorded),
      getOperation = GetOperationResult.Read(existing),
      updateOperation = edited
    )
    val ledger = buildOperationLedger(refs, store)

    val editResult = ledger.editOperation(existing.id, revised)

    assertEquals(editResult, edited)
    assertEquals(refs.updatedOperations.get(), Vector((operation = existing.id, details = revised, maybePlantSubstrate = None)))

  test("should reject logging unavailable pesticides without recording the operation"):
    val pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17)))
    val selected   = care.copy(actions = Set(Pesticide), pesticides = pesticides)
    val refs       = Refs()
    val ledger     = buildOperationLedger(refs, pesticideChecks = Map(pesticides -> FindUnavailablePesticidesResult.Checked(pesticides)))

    val result = ledger.logOperation(plantId, date, selected)

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(pesticides)))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should reject logging unavailable substrate components without recording the repot"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val refs   = Refs()
    val checks = Map(Set(perliteId, unavailable) -> (() => FindUnavailableComponentsResult.Checked(Set(unavailable))))
    val ledger = buildOperationLedger(refs, componentChecks = checks)

    val result = ledger.logOperation(plantId, date, Repot(selected, maybeNote = none[Note]))

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should reject an added unavailable pesticide without rejecting the retained pesticide"):
    val retained    = PesticideId(buildUuid(13))
    val unavailable = PesticideId(buildUuid(17))
    val previous    = care.copy(actions = Set(Pesticide), pesticides = Set(retained))
    val existing    = Operation(OperationId("treatment"), plantId, date, previous)
    val revised     = previous.copy(pesticides = Set(retained, unavailable))
    val refs        = Refs()
    val store       = OperationReplies(getOperation = GetOperationResult.Read(existing))
    val ledger      =
      buildOperationLedger(refs, store, pesticideChecks = Map(Set(unavailable) -> FindUnavailablePesticidesResult.Checked(Set(unavailable))))

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set(unavailable))))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject an added unavailable component without rejecting the retained component"):
    val unavailable = SubstrateComponentId(buildUuid(7))
    val selected    =
      Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(unavailable, share = 50))).getOrElse(fail("invalid substrate"))
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val refs     = Refs()
    val store    = OperationReplies(getOperation = GetOperationResult.Read(existing))
    val checks   = Map(Set(unavailable) -> (() => FindUnavailableComponentsResult.Checked(Set(unavailable))))
    val ledger   = buildOperationLedger(refs, store, componentChecks = checks)

    val result = ledger.editOperation(existing.id, Repot(selected, maybeNote = none[Note]))

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(unavailable))))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should reject invalid care actions before logging or editing"):
    val existing    = Operation(OperationId("watering"), plantId, date, care)
    val invalidCare = List(
      Care(actions = Set(Watered), pesticides = Set(PesticideId(buildUuid(13))), moisture = Wet, maybeNote = none[Note]),
      Care(actions = Set(NoAction, Watered), pesticides = Set.empty, moisture = Wet, maybeNote = none[Note])
    )
    invalidCare.foreach: details =>
      val refs   = Refs()
      val store  = OperationReplies(getOperation = GetOperationResult.Read(existing))
      val ledger = buildOperationLedger(refs, store)
      val error  = InvalidOperationReferences.InvalidCareActions

      val logResult  = ledger.logOperation(plantId, date, details)
      val editResult = ledger.editOperation(existing.id, details)

      assertEquals(logResult, LogOperationResult.InvalidReferences(error))
      assertEquals(editResult, EditOperationResult.InvalidReferences(error))
      assertEquals(refs.recordedOperations.get(), Vector.empty)
      assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should report a missing or archived plant from the store as a log outcome"):
    val cases = List(
      (response = AddOperationResult.PlantMissing, expected = LogOperationResult.PlantMissing),
      (response = AddOperationResult.PlantArchived, expected = LogOperationResult.PlantArchived)
    )
    cases.foreach: scenario =>
      val id     = OperationId(buildUuid(1).toString)
      val store  = OperationReplies(addOperation = scenario.response)
      val refs   = Refs()
      val ledger = buildOperationLedger(refs, store)

      val result = ledger.logOperation(plantId, date, care)

      assertEquals(result, scenario.expected)
      assertEquals(refs.recordedOperations.get(), Vector((operation = Operation(id, plantId, date, care), maybePlantSubstrate = None)))

  test("should preserve catalog read failures when logging care, logging repots, or editing care"):
    val failure  = RuntimeException("catalog unavailable")
    val selected = care.copy(actions = Set(Pesticide), pesticides = Set(PesticideId(buildUuid(13))))
    val existing = Operation(OperationId("treatment"), plantId, date, care)
    val refs     = Refs()
    val store    = OperationReplies(getOperation = GetOperationResult.Read(existing))
    val ledger   = buildOperationLedger(
      refs,
      store,
      componentChecks = Map(Set(perliteId) -> (() => FindUnavailableComponentsResult.ReadFailed(failure))),
      pesticideChecks = Map(selected.pesticides -> FindUnavailablePesticidesResult.ReadFailed(failure))
    )

    val careResult  = ledger.logOperation(plantId, date, selected)
    val repotResult = ledger.logOperation(plantId, date, repot)
    val editResult  = ledger.editOperation(existing.id, selected)

    assertEquals(careResult, LogOperationResult.LoggingFailed(failure))
    assertEquals(repotResult, LogOperationResult.LoggingFailed(failure))
    assertEquals(editResult, EditOperationResult.EditFailed(failure))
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
      val store  = OperationReplies(getOperation = scenario.response)
      val ledger = buildOperationLedger(refs, store)

      val editResult = ledger.editOperation(existing.id, scenario.details)

      assertEquals(editResult, scenario.expected)
      assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should preserve missing and failed outcomes from the operation update"):
    val existing     = Operation(OperationId("watering"), plantId, date, care)
    val expectedCall = (operation = existing.id, details = care, maybePlantSubstrate = None)
    List(EditOperationResult.OperationMissing, EditOperationResult.EditFailed(RuntimeException("write failed"))).foreach: response =>
      val refs   = Refs()
      val store  = OperationReplies(getOperation = GetOperationResult.Read(existing), updateOperation = response)
      val ledger =
        buildOperationLedger(refs, store)

      val editResult = ledger.editOperation(existing.id, care)

      assertEquals(editResult, response)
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
      val store  = OperationReplies(getOperation = scenario.read, removeOperation = scenario.remove)
      val ledger = buildOperationLedger(refs, store)

      val deleteResult = ledger.deleteOperation(existing.id)

      assertEquals(deleteResult, scenario.expected)
      val expectedCalls = scenario.read match
        case GetOperationResult.Read(_) => Vector(existing.id)
        case _                          => Vector.empty[OperationId]
      assertEquals(refs.removedOperations.get(), expectedCalls)

  test("should neither write nor delete a repot when the latest repot cannot be read"):
    val existing = Operation(OperationId("repot"), plantId, date, repot)
    val failure  = RuntimeException("latest repot unavailable")
    val refs     = Refs()
    val store    =
      OperationReplies(getOperation = GetOperationResult.Read(existing), getLatestRepot = Map(plantId -> GetLatestRepotResult.ReadFailed(failure)))
    val ledger = buildOperationLedger(refs, store, componentChecks = perliteAvailable)

    val logResult    = ledger.logOperation(plantId, date, repot)
    val editResult   = ledger.editOperation(existing.id, repot)
    val deleteResult = ledger.deleteOperation(existing.id)

    assertEquals(logResult, LogOperationResult.LoggingFailed(failure))
    assertEquals(editResult, EditOperationResult.EditFailed(failure))
    assertEquals(deleteResult, DeleteOperationResult.DeleteFailed(failure))
    assertEquals(refs.recordedOperations.get(), Vector.empty)
    assertEquals(refs.updatedOperations.get(), Vector.empty)
    assertEquals(refs.removedOperations.get(), Vector.empty)

  test("should finish concurrent operation logs one at a time"):
    val id              = OperationId(buildUuid(1).toString)
    val firstOperation  = Operation(id, plantId, date, repot)
    val secondOperation = Operation(id, plantId, date.plusNanos(1), repot)
    val firstCheck      = CountDownLatch(1)
    val releaseFirst    = CountDownLatch(1)
    val secondCheck     = CountDownLatch(1)
    val checks          = AtomicInteger()
    val refs            = Refs()
    val pausingCheck    = () =>
      checks.incrementAndGet() match
        case 1 =>
          firstCheck.countDown()
          releaseFirst.await()
        case _ => secondCheck.countDown()
      FindUnavailableComponentsResult.Checked(Set.empty)
    val store  = OperationReplies(getLatestRepot = Map(plantId -> GetLatestRepotResult.NotRecorded), addOperation = AddOperationResult.Logged(id))
    val ledger = buildOperationLedger(refs, store, componentChecks = Map(Set(perliteId) -> pausingCheck))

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
    assertEquals(refs.recordedOperations.get(), expected)

  final private case class Refs():
    val recordedOperations = AtomicReference(Vector.empty[(operation: Operation, maybePlantSubstrate: Option[Substrate])])
    val updatedOperations = AtomicReference(Vector.empty[(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate])])
    val removedOperations = AtomicReference(Vector.empty[OperationId])

  final private case class HistoryReplies(
      list: Map[(PlantId, OperationWindow), GetOperationsResult] = Map.empty,
      dateRange: Map[PlantId, GetOperationDateRangeResult] = Map.empty
  )

  final private case class OperationReplies(
      getLatestRepot: Map[PlantId, GetLatestRepotResult] = Map.empty,
      getOperation: GetOperationResult = GetOperationResult.RecordMissing,
      addOperation: AddOperationResult = AddOperationResult.Logged(OperationId(buildUuid(1).toString)),
      updateOperation: EditOperationResult = EditOperationResult.OperationMissing,
      removeOperation: RemoveOperationResult = RemoveOperationResult.Removed
  )

  private def buildOperationLedger(
      refs: Refs = Refs(),
      store: OperationReplies = OperationReplies(),
      history: HistoryReplies = HistoryReplies(),
      componentChecks: Map[Set[SubstrateComponentId], Function0[FindUnavailableComponentsResult]] = Map.empty,
      pesticideChecks: Map[Set[PesticideId], FindUnavailablePesticidesResult] = Map.empty
  )(using ids: IdGenerator) =
    val operations = new OperationStore:
      def getLatestRepot(plant: PlantId): GetLatestRepotResult =
        store.getLatestRepot.getOrElse(plant, fail(s"unexpected latest repot read of $plant"))
      def getOperation(operation: OperationId): GetOperationResult                                       = store.getOperation
      def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult =
        refs.recordedOperations
          .updateAndGet(_.appended((operation = operation, maybePlantSubstrate = maybePlantSubstrate)))
          .pipe(_ => store.addOperation)
      def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult =
        refs.updatedOperations
          .updateAndGet(_.appended((operation = operation, details = details, maybePlantSubstrate = maybePlantSubstrate)))
          .pipe(_ => store.updateOperation)
      def removeOperation(operation: OperationId): RemoveOperationResult =
        refs.removedOperations.updateAndGet(_ :+ operation).pipe(_ => store.removeOperation)
    val reader = new OperationHistoryReader:
      def list(plant: PlantId, window: OperationWindow): GetOperationsResult =
        history.list.getOrElse(plant -> window, fail("no history for the requested window"))
      def dateRange(plant: PlantId): GetOperationDateRangeResult =
        history.dateRange.getOrElse(plant, fail("no date range for the requested plant"))
    val components: SubstrateComponentReader^ = requested => componentChecks.getOrElse(requested, fail(s"unexpected component check of $requested"))()
    val pesticides: PesticideReader^          = requested => pesticideChecks.getOrElse(requested, fail(s"unexpected pesticide check of $requested"))
    given OperationLedgerMetricsApi with
      def incrementAction(kind: ActionType): Unit                            = ()
      def incrementRepot(plant: PlantId): Unit                               = ()
      def incrementMoisture(level: MoistureLevel): Unit                      = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit = ()
      def incrementPesticide(pesticide: PesticideId): Unit                   = ()
    OperationLedger.make(using operations, reader, components, pesticides, ids)
