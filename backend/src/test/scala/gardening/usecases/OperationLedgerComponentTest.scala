package gardening.usecases

import gardening.ports.OperationStore.{GetOperationDateRangeResult, GetOperationResult, GetOperationsResult, GetLatestRepotResult, AddOperationResult, RemoveOperationResult, EditOperationResult, InvalidOperationReferences}
import gardening.ports.PesticideStore.{GetPesticidesResult, AddPesticideResult}
import gardening.ports.PlantStore.{GetPlantResult, GetPlantsResult, AddPlantResult, ArchivedCountResult, UpdatePlantResult}
import gardening.ports.SubstrateStore.{GetSubstrateComponentsResult, AddSubstrateComponentResult, GetSubstrateMixesResult, DeleteSubstrateMixResult}
import gardening.usecases.OperationLedger.{LogOperationResult, DeleteOperationResult}
import gardening.usecases.PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import gardening.usecases.SubstrateCatalog.{ChangeSubstrateComponentResult, AddSubstrateMixResult, FindUnavailableComponentsResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.operations.*
import gardening.ports.{OperationStore, PlantStore, OperationLedgerMetricsApi}
import gardening.domain.plants.*
import gardening.capabilities.{IdGenerator, ExclusiveLock, TestImplicits}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.autoRefine

import language.experimental.captureChecking

import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit.{MILLISECONDS, SECONDS}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import java.util.concurrent.CountDownLatch
import scala.util.chaining.scalaUtilChainingOps

class OperationLedgerComponentTest extends munit.FunSuite with TestImplicits:

  private given metrics: OperationLedgerMetricsApi = new OperationLedgerMetricsApi:
    def incrementAction(kind: ActionType): Unit                            = ()
    def incrementRepot(plant: PlantId): Unit                               = ()
    def incrementMoisture(level: MoistureLevel): Unit                      = ()
    def incrementSubstrateComponent(component: SubstrateComponentId): Unit = ()
    def incrementPesticide(pesticide: PesticideId): Unit                   = ()

  private val date      = Instant.parse("2026-01-01T00:00:00Z")
  private val perliteId = SubstrateComponentId(buildUuid(3))
  private val lecaId    = SubstrateComponentId(buildUuid(7))
  private val vertabId  = PesticideId(buildUuid(13))
  private val neemOilId = PesticideId(buildUuid(17))

  private def substrateOf(parts: SubstratePart*) = Substrate.of(parts.toList).getOrElse(fail("invalid test substrate"))

  private val substrate = substrateOf(SubstratePart(perliteId, share = 100))

  private val plantDetails = PlantDetails(
    species = Species("Ficus lyrata"),
    maybeNickname = Nickname("Fern").some,
    location = Location("Balcony"),
    substrate = substrate,
    status = PlantStatus.Active
  )
  private val plant = Plant(id = PlantId(buildUuid(1).toString), details = plantDetails, registeredAt = Instant.EPOCH)

  private val care = OperationDetails.Care(
    actions = Set(ActionType.Watered),
    pesticides = Set.empty,
    moisture = MoistureLevel.Wet,
    maybeNote = Note("dry").some
  )

  private val repot         = OperationDetails.Repot(substrate, maybeNote = Note("repotted").some)
  private val pesticideCare = care.copy(actions = Set(ActionType.Pesticide))

  private val operation = Operation(OperationId(buildUuid(11).toString), PlantId(buildUuid(1).toString), date, care)
  private val firstPage = OperationWindow(offset = 0, size = 3)

  test("should return operation history while preserving read failures"):
    val readFailure         = RuntimeException("store down")
    val getOperationsResult = GetOperationsResult.Read(OperationPage(Vector(operation), hasNextPage = false))
    val refs                = Refs()

    val result       = buildLedger(refs, getOperationsResult = getOperationsResult).getOperations(plant.id, firstPage)
    val failedResult = buildLedger(getOperationsResult = GetOperationsResult.ReadFailed(readFailure)).getOperations(plant.id, firstPage)

    assertEquals(result, getOperationsResult)
    assertEquals(failedResult, GetOperationsResult.ReadFailed(readFailure))
    assertEquals(refs.requestedOperationWindows.get(), Vector(PlantId(buildUuid(1).toString) -> firstPage))

  test("should read an ordered recorded date range independently of operation pages"):
    val firstRecorded = date
    val lastRecorded  = date.plusSeconds(60)
    val recorded      = OperationDateRange.fromDates(List(firstRecorded, lastRecorded))
    val failure       = RuntimeException("date read failed")

    val recordedRefs = Refs()

    val recordedResult =
      buildLedger(recordedRefs, operationDateRangeResult = GetOperationDateRangeResult.Read(recorded)).getOperationDateRange(plant.id)
    val emptyResult   = buildLedger().getOperationDateRange(plant.id)
    val missingResult = buildLedger(operationDateRangeResult = GetOperationDateRangeResult.PlantMissing).getOperationDateRange(plant.id)
    val failedResult  = buildLedger(operationDateRangeResult = GetOperationDateRangeResult.ReadFailed(failure)).getOperationDateRange(plant.id)

    val expectedRecorded = GetOperationDateRangeResult.Read(recorded)
    val expectedEmpty    = GetOperationDateRangeResult.Read(OperationDateRange.Empty)
    assertEquals(recordedResult, expectedRecorded)
    assertEquals(emptyResult, expectedEmpty)
    assertEquals(missingResult, GetOperationDateRangeResult.PlantMissing)
    assertEquals(failedResult, GetOperationDateRangeResult.ReadFailed(failure))
    assertEquals(recordedRefs.requestedDateRanges.get(), Vector(plant.id))
    assertEquals(recordedRefs.requestedOperationWindows.get(), Vector.empty)

  test("should log a care operation once the catalog finds all its pesticides available"):
    val selectedCare = pesticideCare.copy(pesticides = Set(vertabId, neemOilId))
    val refs         = Refs()

    val ledger = buildLedger(refs)
    val result = ledger.logOperation(plant.id, date, selectedCare)
    assertEquals(result, LogOperationResult.Logged(OperationId(buildUuid(1).toString)))
    assertEquals(refs.checkedPesticides.get(), Vector(Set(vertabId, neemOilId)))

  test("should reject logging a care operation that references unavailable pesticides, without recording it"):
    val selectedCare = pesticideCare.copy(pesticides = Set(vertabId, neemOilId))
    val refs         = Refs()
    val unavailable  = FindUnavailablePesticidesResult.Checked(Set(vertabId, neemOilId))

    val result = buildLedger(refs, unavailablePesticidesResult = unavailable).logOperation(plant.id, date, selectedCare)

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set(vertabId, neemOilId))))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should reject logging a repot operation that references unavailable substrate components, without recording it"):
    val selectedSubstrate = substrateOf(SubstratePart(perliteId, 50), SubstratePart(lecaId, 50))
    val unavailable       = FindUnavailableComponentsResult.Checked(Set(lecaId))
    val refs              = Refs()

    val result =
      buildLedger(refs, unavailableComponentsResult = unavailable).logOperation(plant.id, date, OperationDetails.Repot(selectedSubstrate, none))

    assertEquals(result, LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(lecaId))))
    assertEquals(refs.checkedComponents.get(), Vector(Set(perliteId, lecaId)))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should preserve pesticide and substrate catalog read failures when validating an operation"):
    val readFailure          = RuntimeException("catalog unavailable")
    val selectedCare         = pesticideCare.copy(pesticides = Set(vertabId))
    val failedPesticideCheck = FindUnavailablePesticidesResult.ReadFailed(readFailure)

    val careResult  = buildLedger(unavailablePesticidesResult = failedPesticideCheck).logOperation(plant.id, date, selectedCare)
    val repotResult =
      buildLedger(unavailableComponentsResult = FindUnavailableComponentsResult.ReadFailed(readFailure)).logOperation(plant.id, date, repot)
    val editResult = buildLedger(unavailablePesticidesResult = failedPesticideCheck).editOperation(operation.id, selectedCare)

    assertEquals(careResult, LogOperationResult.LoggingFailed(readFailure))
    assertEquals(repotResult, LogOperationResult.LoggingFailed(readFailure))
    assertEquals(editResult, EditOperationResult.EditFailed(readFailure))

  test("should reject editing an operation to reference unknown pesticides, without writing"):
    val existing     = operation.copy(details = pesticideCare.copy(pesticides = Set(vertabId)))
    val selectedCare = pesticideCare.copy(pesticides = Set(vertabId, neemOilId))
    val refs         = Refs()
    val unavailable  = FindUnavailablePesticidesResult.Checked(Set(neemOilId))

    val result = buildLedger(refs, getOperationResult = GetOperationResult.Read(existing), unavailablePesticidesResult = unavailable)
      .editOperation(operation.id, selectedCare)
    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set(neemOilId))))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should allow an edit that retains an archived pesticide and adds an active pesticide"):
    val existing = operation.copy(details = pesticideCare.copy(pesticides = Set(vertabId)))
    val revised  = pesticideCare.copy(pesticides = Set(vertabId, neemOilId))
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val refs     = Refs()
    val ledger   = buildLedger(refs, getOperationResult = GetOperationResult.Read(existing), updateOperationResult = edited)

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, edited)
    assertEquals(refs.checkedPesticides.get(), Vector(Set(neemOilId)))

  test("should allow a repot edit retaining an archived component without reading the catalog"):
    val existing = operation.copy(details = repot)
    val revised  = repot.copy(maybeNote = Note("Corrected note").some)
    val edited   = EditOperationResult.Edited(existing.copy(details = revised))
    val offline  = FindUnavailableComponentsResult.ReadFailed(RuntimeException("catalog unavailable"))
    val refs     = Refs()
    val ledger   =
      buildLedger(refs, getOperationResult = GetOperationResult.Read(existing), unavailableComponentsResult = offline, updateOperationResult = edited)

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, edited)
    assertEquals(refs.checkedComponents.get(), Vector.empty)

  test("should reject adding an unavailable component to a repot without rejecting the retained component"):
    val existing    = operation.copy(details = repot)
    val revised     = repot.copy(substrate = substrateOf(SubstratePart(perliteId, 50), SubstratePart(lecaId, 50)))
    val unavailable = FindUnavailableComponentsResult.Checked(Set(lecaId))
    val refs        = Refs()
    val ledger      = buildLedger(refs, getOperationResult = GetOperationResult.Read(existing), unavailableComponentsResult = unavailable)

    val result = ledger.editOperation(existing.id, revised)

    assertEquals(result, EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set(lecaId))))
    assertEquals(refs.checkedComponents.get(), Vector(Set(lecaId)))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  List(
    "pesticides without the pesticide action" -> care.copy(pesticides = Set(vertabId)),
    "noAction with another action"            -> care.copy(actions = Set(ActionType.NoAction, ActionType.Watered))
  ).foreach: (scenario, invalidCare) =>
    test(s"should reject $scenario when logging or editing"):
      val refs   = Refs()
      val ledger = buildLedger(refs)
      val error  = InvalidOperationReferences.InvalidCareActions

      assertEquals(ledger.logOperation(plant.id, date, invalidCare), LogOperationResult.InvalidReferences(error))
      assertEquals(ledger.editOperation(operation.id, invalidCare), EditOperationResult.InvalidReferences(error))
      assertEquals(refs.recordedOperations.get(), Vector.empty)
      assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should record the caller's operation instant"):
    val refs         = Refs()
    val selectedDate = date.plusSeconds(120)

    val result = buildLedger(refs).logOperation(plant.id, selectedDate, care)

    val id = OperationId(buildUuid(1).toString)
    assertEquals(result, LogOperationResult.Logged(id))
    assertEquals(refs.recordedOperations.get(), Vector(Operation(id, plant.id, selectedDate, care)))

  test("should reject new care and repot for an archived plant without recording history"):
    val archivedPlant  = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val getPlantResult = GetPlantResult.Read(archivedPlant)
    val refs           = Refs()

    val ledger      = buildLedger(refs, getPlantResult = getPlantResult)
    val careResult  = ledger.logOperation(plant.id, date, care)
    val repotResult = ledger.logOperation(plant.id, date, repot)

    assertEquals(careResult, LogOperationResult.PlantArchived)
    assertEquals(repotResult, LogOperationResult.PlantArchived)
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should preserve missing and unreadable plant failures when logging"):
    val readFailure = RuntimeException("plant unavailable")
    val refs        = Refs()

    val missing = buildLedger(refs, getPlantResult = GetPlantResult.RecordMissing).logOperation(plant.id, date, care)
    val failed  = buildLedger(refs, getPlantResult = GetPlantResult.ReadFailed(readFailure)).logOperation(plant.id, date, care)

    assertEquals(missing, LogOperationResult.PlantMissing)
    assertEquals(failed, LogOperationResult.LoggingFailed(readFailure))
    assertEquals(refs.recordedOperations.get(), Vector.empty)

  test("should amend care without changing the plant"):
    val refs = Refs()

    assertEquals(buildLedger(refs).editOperation(operation.id, care), EditOperationResult.Edited(operation))
    assertEquals(refs.updatedOperations.get(), Vector(operation.id -> care))

  test("should reject invalid edit requests before writing"):
    val readFailure = RuntimeException("store down")
    val refs        = Refs()

    val typeMismatchResult = buildLedger(refs).editOperation(operation.id, repot)
    val missingResult      = buildLedger(refs, getOperationResult = GetOperationResult.RecordMissing).editOperation(OperationId("nope"), care)
    val unreadableResult   = buildLedger(refs, getOperationResult = GetOperationResult.ReadFailed(readFailure)).editOperation(operation.id, care)

    assertEquals(typeMismatchResult, EditOperationResult.OperationTypeMismatch)
    assertEquals(missingResult, EditOperationResult.OperationMissing)
    assertEquals(unreadableResult, EditOperationResult.EditFailed(readFailure))
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should preserve an unexpected updateOperation outcome when editing"):
    val ledger = buildLedger(updateOperationResult = EditOperationResult.OperationMissing)
    val result = ledger.editOperation(operation.id, care)
    assertEquals(result, EditOperationResult.OperationMissing)

  test("should surface an edit failure from the store"):
    val cause  = RuntimeException("store down")
    val ledger = buildLedger(updateOperationResult = EditOperationResult.EditFailed(cause))
    val result = ledger.editOperation(operation.id, care)
    assertEquals(result, EditOperationResult.EditFailed(cause))

  test("should delete a care operation"):
    val refs   = Refs()
    val ledger = buildLedger(refs, getOperationResult = GetOperationResult.Read(operation))

    assertEquals(ledger.deleteOperation(operation.id), DeleteOperationResult.Deleted)
    assertEquals(refs.removedOperations.get(), Vector(operation.id))

  test("should preserve missing, unreadable, and write-failed outcomes when deleting"):
    val readFailure            = RuntimeException("store down")
    val latestRepotFailure     = RuntimeException("latest repot unavailable")
    val removeFailure          = RuntimeException("remove failed")
    val existingRepot          = Operation(OperationId(buildUuid(11).toString), plant.id, date, repot)
    val getExistingRepotResult = GetOperationResult.Read(existingRepot)
    val getLatestRepotFailure  = GetLatestRepotResult.ReadFailed(latestRepotFailure)
    val getOperationReadResult = GetOperationResult.Read(operation)
    val removeOperationFailure = RemoveOperationResult.RemoveFailed(removeFailure)

    val missingResult           = buildLedger(getOperationResult = GetOperationResult.RecordMissing).deleteOperation(OperationId("nope"))
    val unreadableResult        = buildLedger(getOperationResult = GetOperationResult.ReadFailed(readFailure)).deleteOperation(operation.id)
    val latestRepotFailedResult =
      buildLedger(getOperationResult = getExistingRepotResult, getLatestRepotResult = getLatestRepotFailure).deleteOperation(existingRepot.id)
    val writeFailedResult =
      buildLedger(getOperationResult = getOperationReadResult, removeOperationResult = removeOperationFailure).deleteOperation(operation.id)

    assertEquals(missingResult, DeleteOperationResult.OperationMissing)
    assertEquals(unreadableResult, DeleteOperationResult.DeleteFailed(readFailure))
    assertEquals(latestRepotFailedResult, DeleteOperationResult.DeleteFailed(latestRepotFailure))
    assertEquals(writeFailedResult, DeleteOperationResult.DeleteFailed(removeFailure))

  test("should request a substrate update only when the logged repot is latest by date then id"):
    val previous = Operation(OperationId(buildUuid(1).toString), plant.id, date, repot)
    val latest   = GetLatestRepotResult.Found(previous)
    val refs     = Refs()
    val earlier  = buildLedger(refs, getLatestRepotResult = latest, nextId = () => buildUuid(2))
    val sameDate = buildLedger(refs, getLatestRepotResult = latest, nextId = () => buildUuid(0))
    val later    = buildLedger(refs, getLatestRepotResult = latest, nextId = () => buildUuid(2))
    val first    = buildLedger(refs)

    val _ = earlier.logOperation(plant.id, date.minusNanos(1), repot)
    val _ = sameDate.logOperation(plant.id, date, repot)
    val _ = later.logOperation(plant.id, date, repot)
    val _ = sameDate.logOperation(plant.id, date.plusNanos(1), repot)
    val _ = first.logOperation(plant.id, date, repot)

    assertEquals(refs.addedSubstrates.get(), Vector(None, None, substrate.some, substrate.some, substrate.some))

  test("should return missing when the operation vanishes before deletion"):
    val ledger = buildLedger(removeOperationResult = RemoveOperationResult.OperationMissing)

    assertEquals(ledger.deleteOperation(operation.id), DeleteOperationResult.OperationMissing)

  test("should request a substrate update only when editing the latest repot"):
    val existingRepot = operation.copy(details = repot)
    val read          = GetOperationResult.Read(existingRepot)
    val refs          = Refs()
    val edited        = EditOperationResult.Edited(existingRepot)
    val latest        =
      buildLedger(refs, getOperationResult = read, getLatestRepotResult = GetLatestRepotResult.Found(existingRepot), updateOperationResult = edited)
    val older =
      buildLedger(refs, getOperationResult = read, getLatestRepotResult = GetLatestRepotResult.Found(existingRepot.copy(id = OperationId("later"))))
    val notRecorded = buildLedger(refs, getOperationResult = read)

    assertEquals(latest.editOperation(existingRepot.id, repot), edited)
    val _ = older.editOperation(existingRepot.id, repot)
    val _ = notRecorded.editOperation(existingRepot.id, repot)
    assertEquals(refs.updatedSubstrates.get(), Vector(substrate.some, None, None))

  test("should not write a repot when reading the latest repot fails"):
    val cause  = RuntimeException("store down")
    val refs   = Refs()
    val ledger = buildLedger(
      refs,
      getOperationResult = GetOperationResult.Read(operation.copy(details = repot)),
      getLatestRepotResult = GetLatestRepotResult.ReadFailed(cause)
    )

    assertEquals(ledger.logOperation(plant.id, date, repot), LogOperationResult.LoggingFailed(cause))
    assertEquals(ledger.editOperation(operation.id, repot), EditOperationResult.EditFailed(cause))
    assertEquals(refs.recordedOperations.get(), Vector.empty)
    assertEquals(refs.updatedOperations.get(), Vector.empty)

  test("should finish concurrent operation logs one at a time"):
    val firstOperation  = Operation(OperationId(buildUuid(1).toString), PlantId(buildUuid(1).toString), date, care)
    val secondOperation = Operation(OperationId(buildUuid(2).toString), PlantId(buildUuid(1).toString), date.plusNanos(1), care)
    val firstIdCall     = CountDownLatch(1)
    val releaseFirst    = CountDownLatch(1)
    val secondIdCall    = CountDownLatch(1)
    val idCalls         = AtomicInteger()
    val idGen           = new IdGenerator:
      override def nextId(): UUID =
        idCalls.incrementAndGet() match
          case 1 =>
            firstIdCall.countDown()
            releaseFirst.await()
            buildUuid(1)
          case _ =>
            secondIdCall.countDown()
            buildUuid(2)
    val refs   = Refs()
    val ledger = buildLedger(refs, nextId = () => idGen.nextId())

    val firstThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(PlantId(buildUuid(1).toString), date, care)
    assert(firstIdCall.await(1, SECONDS))
    val secondThread = Thread.ofVirtual().start: () =>
      val _ = ledger.logOperation(PlantId(buildUuid(1).toString), date.plusNanos(1), care)
    val overtook = secondIdCall.await(100, MILLISECONDS)
    releaseFirst.countDown()
    firstThread.join()
    secondThread.join()

    assertEquals(overtook, false)
    assertEquals(refs.recordedOperations.get(), Vector(firstOperation, secondOperation))

  test("should delete a non-latest repot"):
    val olderRepot           = Operation(OperationId(buildUuid(11).toString), plant.id, date, repot)
    val newerRepot           = Operation(OperationId("o2"), plant.id, date.plusSeconds(60), repot)
    val getOperationResult   = GetOperationResult.Read(olderRepot)
    val getLatestRepotResult = GetLatestRepotResult.Found(newerRepot)
    val refs                 = Refs()

    val ledger = buildLedger(refs, getOperationResult = getOperationResult, getLatestRepotResult = getLatestRepotResult)

    assertEquals(ledger.deleteOperation(olderRepot.id), DeleteOperationResult.Deleted)
    assertEquals(refs.removedOperations.get(), Vector(olderRepot.id))

  test("should reject deleting a plant's latest repot"):
    val onlyRepot            = Operation(OperationId(buildUuid(11).toString), plant.id, date, repot)
    val getOperationResult   = GetOperationResult.Read(onlyRepot)
    val getLatestRepotResult = GetLatestRepotResult.Found(onlyRepot)
    val refs                 = Refs()

    val ledger = buildLedger(refs, getOperationResult = getOperationResult, getLatestRepotResult = getLatestRepotResult)

    assertEquals(ledger.deleteOperation(onlyRepot.id), DeleteOperationResult.CannotDeleteLatestRepot)
    assertEquals(refs.removedOperations.get(), Vector.empty)

  test("should allow deleting a repot when its plant has no latest repot on record"):
    val orphanRepot        = Operation(OperationId(buildUuid(11).toString), plant.id, date, repot)
    val getOperationResult = GetOperationResult.Read(orphanRepot)
    val refs               = Refs()

    val ledger = buildLedger(refs, getOperationResult = getOperationResult, getLatestRepotResult = GetLatestRepotResult.NotRecorded)

    assertEquals(ledger.deleteOperation(orphanRepot.id), DeleteOperationResult.Deleted)
    assertEquals(refs.removedOperations.get(), Vector(orphanRepot.id))

  final private case class Refs():
    val requestedOperationWindows: AtomicReference[Vector[(PlantId, OperationWindow)]] = AtomicReference(Vector.empty)
    val requestedDateRanges: AtomicReference[Vector[PlantId]]                          = AtomicReference(Vector.empty)
    val recordedOperations: AtomicReference[Vector[Operation]]                         = AtomicReference(Vector.empty)
    val addedSubstrates: AtomicReference[Vector[Option[Substrate]]]                    = AtomicReference(Vector.empty)
    val updatedOperations: AtomicReference[Vector[(OperationId, OperationDetails)]]    = AtomicReference(Vector.empty)
    val updatedSubstrates: AtomicReference[Vector[Option[Substrate]]]                  = AtomicReference(Vector.empty)
    val removedOperations: AtomicReference[Vector[OperationId]]                        = AtomicReference(Vector.empty)
    val checkedComponents: AtomicReference[Vector[Set[SubstrateComponentId]]]          = AtomicReference(Vector.empty)
    val checkedPesticides: AtomicReference[Vector[Set[PesticideId]]]                   = AtomicReference(Vector.empty)

  private def buildLedger(
      refs: Refs = Refs(),
      getPlantResult: GetPlantResult = GetPlantResult.Read(plant),
      getOperationsResult: GetOperationsResult = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)),
      operationDateRangeResult: GetOperationDateRangeResult = GetOperationDateRangeResult.Read(OperationDateRange.Empty),
      getLatestRepotResult: GetLatestRepotResult = GetLatestRepotResult.NotRecorded,
      getOperationResult: GetOperationResult = GetOperationResult.Read(operation),
      addOperationResult: AddOperationResult = AddOperationResult.Logged(OperationId(buildUuid(1).toString)),
      updateOperationResult: EditOperationResult = EditOperationResult.Edited(operation),
      removeOperationResult: RemoveOperationResult = RemoveOperationResult.Removed,
      unavailableComponentsResult: FindUnavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set.empty),
      unavailablePesticidesResult: FindUnavailablePesticidesResult = FindUnavailablePesticidesResult.Checked(Set.empty),
      nextId: () => UUID = () => buildUuid(1)
  ) =
    val plantStore = new PlantStore:
      override def addPlant(plant: Plant): AddPlantResult          = fail("operations must not add plants")
      override def getPlants(status: PlantStatus): GetPlantsResult = fail("operations must not list plants")
      override def getArchivedCount: ArchivedCountResult           = fail("operations must not count plants")
      override def getPlant(plant: PlantId): GetPlantResult        = getPlantResult
      override def updatePlant(plant: Plant): UpdatePlantResult    = fail("operations must not update plants")
    val store = new OperationStore:
      override def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult =
        refs.requestedOperationWindows.updateAndGet(_ :+ (plant -> window)).pipe(_ => getOperationsResult)
      override def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult =
        refs.requestedDateRanges.updateAndGet(_ :+ plant).pipe(_ => operationDateRangeResult)
      override def getLatestRepot(plant: PlantId): GetLatestRepotResult                                           = getLatestRepotResult
      override def getOperation(operation: OperationId): GetOperationResult                                       = getOperationResult
      override def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult =
        val _ = refs.addedSubstrates.updateAndGet(_ :+ maybePlantSubstrate)
        refs.recordedOperations.updateAndGet(_ :+ operation).pipe(_ => addOperationResult)
      override def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult =
        val _ = refs.updatedSubstrates.updateAndGet(_ :+ maybePlantSubstrate)
        refs.updatedOperations.updateAndGet(_ :+ (operation -> details)).pipe(_ => updateOperationResult)
      override def removeOperation(operation: OperationId): RemoveOperationResult =
        refs.removedOperations.updateAndGet(_ :+ operation).pipe(_ => removeOperationResult)
    val substrateCatalog = new SubstrateCatalog:
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        refs.checkedComponents.updateAndGet(_ :+ selected).pipe(_ => unavailableComponentsResult)
      override def getSubstrateComponents: GetSubstrateComponentsResult =
        fail("operations must not list substrate components")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        fail("operations must not write substrate components")
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("operations must not edit substrate components")
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        fail("operations must not archive substrate components")
      override def getSubstrateMixes: GetSubstrateMixesResult =
        fail("operations must not read substrate mixes")
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("operations must not write substrate mixes")
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        fail("operations must not delete substrate mixes")
    val pesticideCatalog = new PesticideCatalog:
      override def findUnavailablePesticides(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
        refs.checkedPesticides.updateAndGet(_ :+ selected).pipe(_ => unavailablePesticidesResult)
      override def getPesticides: GetPesticidesResult                                         = fail("operations must not list pesticides")
      override def addPesticide(data: PesticideData): AddPesticideResult                      = fail("operations must not write pesticides")
      override def editPesticide(id: PesticideId, data: PesticideData): ChangePesticideResult =
        fail("operations must not edit pesticides")
      override def archivePesticide(id: PesticideId): ChangePesticideResult =
        fail("operations must not archive pesticides")
    OperationLedger.make(using store, plantStore, substrateCatalog, pesticideCatalog, () => nextId(), ExclusiveLock.make())
