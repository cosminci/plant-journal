package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.ports.OperationStore.{GetOperationDateRangeResult, GetOperationResult, GetOperationsResult, GetLatestRepotResult, AddOperationResult, RemoveOperationResult, EditOperationResult}
import gardening.ports.PlantStore.{GetPlantResult, UpdatePlantResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.ports.{OperationStore, PlantStore}
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import com.augustnagro.magnum.Transactor
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteOperationStoreSeamIntegrationTest extends FunSuite:

  private val perliteId = SubstrateComponentId(buildUuid(3))

  private val date       = Instant.parse("2026-01-01T00:00:00Z")
  private val sand3to5Id = SubstrateComponentId(buildUuid(5))
  private val lecaId     = SubstrateComponentId(buildUuid(7))
  private val vertabId   = PesticideId(buildUuid(13))
  private val neemOilId  = PesticideId(buildUuid(17))
  private val fullWindow = OperationWindow(offset = 0, size = 10)

  private val perliteSubstrate    = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid perlite substrate"))
  private val sand3to5Substrate   = Substrate.of(List(SubstratePart(sand3to5Id, share = 100))).getOrElse(fail("invalid sand substrate"))
  private val lecaSubstrate       = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid LECA substrate"))
  private val defaultPlantDetails = PlantDetails(Species("Ficus lyrata"), none, Location("Balcony"), perliteSubstrate, PlantStatus.Active)
  private val care = OperationDetails.Care(Set(ActionType.Watered, ActionType.Fertilized), Set.empty, MoistureLevel.Wet, Note("a little dry").some)

  test("should round-trip a care operation without changing plant substrate"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, care.copy(pesticides = Set(vertabId, neemOilId)))

      val logged     = operationStore.addOperation(operation, maybePlantSubstrate = None)
      val storedKind = readQueryString(dataSource, "select kind from operation where id = ?", operation.id.value)
      val page       = operationStore.getOperations(PlantId("p1"), fullWindow)
      val plant      = plantStore.getPlant(PlantId("p1"))

      assertEquals(logged, AddOperationResult.Logged(operation.id))
      assertEquals(storedKind, "Care")
      assertEquals(page, GetOperationsResult.Read(OperationPage(Vector(operation), hasNextPage = false)))
      assertEquals(plant, GetPlantResult.Read(Plant(PlantId("p1"), defaultPlantDetails, java.time.Instant.EPOCH)))

  test("should page operations by timestamp descending with an identifier tie-breaker"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val first      = Operation(OperationId("o1"), PlantId("p1"), date, care)
      val second     = Operation(OperationId("o2"), PlantId("p1"), date.plusMillis(100), care)
      val third      = Operation(OperationId("o3"), PlantId("p1"), date.plusNanos(100_500_000), care)
      val fourth     = Operation(OperationId("o4"), PlantId("p1"), date.plusNanos(100_500_000), care)
      val operations = Vector(first, second, third, fourth)
      val logged     = operations.map(operation => operationStore.addOperation(operation, maybePlantSubstrate = None))

      val firstPage  = operationStore.getOperations(PlantId("p1"), OperationWindow(offset = 0, size = 3))
      val secondPage = operationStore.getOperations(PlantId("p1"), OperationWindow(offset = 3, size = 3))
      val finalPage  = operationStore.getOperations(PlantId("p1"), OperationWindow(offset = 4, size = 3))

      val expectedFirst  = GetOperationsResult.Read(OperationPage(Vector(fourth, third, second), hasNextPage = true))
      val expectedSecond = GetOperationsResult.Read(OperationPage(Vector(first), hasNextPage = false))
      val expectedFinal  = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false))
      assertEquals(logged, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(firstPage, expectedFirst)
      assertEquals(secondPage, expectedSecond)
      assertEquals(finalPage, expectedFinal)

  test("should report the latest repot ignoring care history, with an identifier tie-breaker"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      seedPlant(dataSource, id = "no-repots")
      val careOp      = Operation(OperationId("o0"), PlantId("p1"), date.plusSeconds(120), care)
      val careOnly    = Operation(OperationId("care-only"), PlantId("no-repots"), date, care)
      val olderRepot  = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(sand3to5Substrate, none))
      val tiedRepot   = Operation(OperationId("o2"), PlantId("p1"), date.plusSeconds(60), OperationDetails.Repot(lecaSubstrate, none))
      val latestRepot = Operation(OperationId("o3"), PlantId("p1"), date.plusSeconds(60), OperationDetails.Repot(perliteSubstrate, none))
      List(careOp, careOnly, olderRepot, tiedRepot, latestRepot).foreach: operation =>
        operationStore.addOperation(operation, maybePlantSubstrate = None)

      val found   = operationStore.getLatestRepot(PlantId("p1"))
      val noRepot = operationStore.getLatestRepot(PlantId("no-repots"))
      val missing = operationStore.getLatestRepot(PlantId("no-such-plant"))

      assertEquals(found, GetLatestRepotResult.Found(latestRepot))
      assertEquals(noRepot, GetLatestRepotResult.NotRecorded)
      assertEquals(missing, GetLatestRepotResult.NotRecorded)

  test("should read earliest and latest dates across all archived operations without decoding history"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "archived")
      seedPlant(dataSource, id = "other")
      val archivedId     = PlantId("archived")
      val earliest       = date.minusSeconds(60)
      val latest         = date.plusSeconds(60)
      val recorded       = Vector.tabulate(12)(index => Operation(OperationId(s"a-$index"), archivedId, date.plusSeconds(index.toLong), care))
      val first          = Operation(OperationId("first"), archivedId, earliest, care)
      val last           = Operation(OperationId("last"), archivedId, latest, care)
      val otherOperation = Operation(OperationId("other"), PlantId("other"), date.plusSeconds(9999), care)
      val operations     = recorded :+ first :+ last
      val logged         = operations.map(operation => operationStore.addOperation(operation, maybePlantSubstrate = None))
      val otherLog       = operationStore.addOperation(otherOperation, maybePlantSubstrate = None)
      val archived       = plantStore.updatePlant(Plant(archivedId, defaultPlantDetails.copy(status = PlantStatus.Archived), java.time.Instant.EPOCH))
      execute(dataSource, "update operation set payload = '{\"malformed\":true}' where id = ?", "a-5")

      val actual  = operationStore.getOperationDateRange(archivedId)
      val missing = operationStore.getOperationDateRange(PlantId("missing"))

      assertEquals(logged, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(otherLog, AddOperationResult.Logged(otherOperation.id))
      assertEquals(archived, UpdatePlantResult.Updated)
      assertRecordedRange(actual, first = earliest, last = latest)
      assertEquals(missing, GetOperationDateRangeResult.PlantMissing)

  test("should return an empty date range for a plant without operations"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "archived", status = PlantStatus.Archived)

      val result = resource.operationStore.getOperationDateRange(PlantId("archived"))

      assertEquals(result, GetOperationDateRangeResult.Read(OperationDateRange.Empty))

  test("should show the same first and last date for one recorded operation"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "single")
      val single = Operation(OperationId("single"), PlantId("single"), date, care)

      val logged   = operationStore.addOperation(single, maybePlantSubstrate = None)
      val archived =
        plantStore.updatePlant(Plant(single.plantId, defaultPlantDetails.copy(status = PlantStatus.Archived), Instant.EPOCH))
      val actual = operationStore.getOperationDateRange(single.plantId)

      assertEquals(logged, AddOperationResult.Logged(single.id))
      assertEquals(archived, UpdatePlantResult.Updated)
      assertRecordedRange(actual, first = date, last = date)

  test("should order archived care dates by instant across timestamp precisions"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "archived")
      val plantId = PlantId("archived")
      val first   = Operation(OperationId("first"), plantId, date, care)
      val last    = Operation(OperationId("last"), plantId, date, care)

      val firstLog = operationStore.addOperation(first, maybePlantSubstrate = None)
      val lastLog  = operationStore.addOperation(last, maybePlantSubstrate = None)
      val archived = plantStore.updatePlant(Plant(plantId, defaultPlantDetails.copy(status = PlantStatus.Archived), java.time.Instant.EPOCH))
      execute(dataSource, "update operation set date = '2026-01-01T00:00:00Z' where id = ?", first.id.value)
      execute(dataSource, "update operation set date = '2026-01-01T00:00:00.001Z' where id = ?", last.id.value)
      val actual = operationStore.getOperationDateRange(plantId)

      val earliest = Instant.parse("2026-01-01T00:00:00Z")
      val latest   = Instant.parse("2026-01-01T00:00:00.001Z")
      assertEquals(firstLog, AddOperationResult.Logged(first.id))
      assertEquals(lastLog, AddOperationResult.Logged(last.id))
      assertEquals(archived, UpdatePlantResult.Updated)
      assertRecordedRange(actual, first = earliest, last = latest)

  private def assertRecordedRange(actual: GetOperationDateRangeResult, first: Instant, last: Instant): Unit =
    actual match
      case GetOperationDateRangeResult.Read(OperationDateRange.Recorded(earliest, latest)) =>
        assertEquals((earliest, latest), (first, last))
      case other => fail(s"Expected a recorded range, got $other")

  test("should report a malformed operation date instead of presenting a partial range"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      val plantId        = PlantId("malformed")
      val first          = Operation(OperationId("first"), plantId, date.minusSeconds(60), care)
      val middle         = Operation(OperationId("middle"), plantId, date, care)
      val last           = Operation(OperationId("last"), plantId, date.plusSeconds(60), care)
      val operations     = Vector(first, middle, last)
      seedPlant(dataSource, id = plantId.value)

      val logged = operations.map(operation => operationStore.addOperation(operation, maybePlantSubstrate = None))
      execute(dataSource, "update operation set date = '2026-01-01T00:00:00BAD' where id = ?", middle.id.value)
      val actual = operationStore.getOperationDateRange(plantId)

      assertEquals(logged, operations.map(operation => AddOperationResult.Logged(operation.id)))
      actual match
        case GetOperationDateRangeResult.ReadFailed(reason) =>
          assertEquals(reason.getMessage, "invalid stored operation date: 2026-01-01T00:00:00BAD")
        case other => fail(s"expected ReadFailed, got $other")

  test("should round-trip a care observation without actions"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val observation = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Care(Set.empty, Set.empty, care.moisture, none))

      val logged = operationStore.addOperation(observation, maybePlantSubstrate = None)
      val page   = operationStore.getOperations(PlantId("p1"), fullWindow)

      assertEquals(logged, AddOperationResult.Logged(observation.id))
      assertEquals(page, GetOperationsResult.Read(OperationPage(Vector(observation), hasNextPage = false)))

  test("should persist a repot without changing the plant"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(sand3to5Substrate, Note("new mix").some))

      val logged     = operationStore.addOperation(operation, maybePlantSubstrate = None)
      val storedKind = readQueryString(dataSource, "select kind from operation where id = ?", operation.id.value)
      val found      = operationStore.getOperation(operation.id)
      val plant      = plantStore.getPlant(PlantId("p1"))

      assertEquals(logged, AddOperationResult.Logged(operation.id))
      assertEquals(storedKind, "Repot")
      assertEquals(found, GetOperationResult.Read(operation))
      assertEquals(plant, GetPlantResult.Read(Plant(PlantId("p1"), defaultPlantDetails, java.time.Instant.EPOCH)))

  private val insertQuery = "insert into operation (id, plant_id, date, kind, payload, is_watering) values (?, ?, ?, ?, ?, 0)"
  test("should reject unknown operation kinds and malformed JSON payloads"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")

      val recordedAt = date.toString
      val repotAt    = date.plusNanos(1).toString

      def insertOperation(id: String, at: String, kind: String, payload: String): Unit =
        execute(dataSource, insertQuery, id, "p1", at, kind, payload)

      val unknownKind           = intercept[SQLException](insertOperation("unknown-kind", recordedAt, "Unknown", "{}"))
      val malformedCarePayload  = intercept[SQLException](insertOperation("malformed-payload", recordedAt, "Care", "not-json"))
      val malformedRepotPayload = intercept[SQLException](insertOperation("malformed-repot", repotAt, "Repot", "not-json"))

      assert(unknownKind.getMessage.contains("CHECK constraint failed"))
      assert(malformedCarePayload.getMessage.contains("CHECK constraint failed"))
      assert(malformedRepotPayload.getMessage.contains("CHECK constraint failed"))

  test("should return no operation for an unknown id"):
    Using.resource(openStoreResource): resource =>
      val operationStore = resource.operationStore

      val found = operationStore.getOperation(OperationId("missing"))
      val page  = operationStore.getOperations(PlantId("missing"), fullWindow)

      assertEquals(found, GetOperationResult.RecordMissing)
      assertEquals(page, GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)))

  test("should fail when stored operation data is corrupt"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val repot = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(perliteSubstrate, none))
      assertEquals(operationStore.addOperation(repot, maybePlantSubstrate = None), AddOperationResult.Logged(repot.id))
      val repotPayload = s"""{"substrate":[{"component":"${perliteId.value}","share":60},{"component":"${perliteId.value}","share":60}]}"""
      execute(dataSource, "update operation set payload = ? where id = ?", repotPayload, "o1")

      val invalidRepot = "invalid stored operation payload: DecodingFailure at .substrate: DuplicateComponent"
      operationStore.getOperations(PlantId("p1"), fullWindow) match
        case GetOperationsResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                      => fail(s"expected corrupt operation page, got $other")
      operationStore.getOperation(repot.id) match
        case GetOperationResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                     => fail(s"expected corrupt operation, got $other")
      operationStore.getLatestRepot(PlantId("p1")) match
        case GetLatestRepotResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                       => fail(s"expected corrupt latest repot, got $other")

      val careOperation = Operation(OperationId("o2"), PlantId("p1"), date.plusNanos(1), care)
      assertEquals(operationStore.addOperation(careOperation, maybePlantSubstrate = None), AddOperationResult.Logged(careOperation.id))
      val carePayload = """{"actions":["Unknown"],"pesticides":[],"moisture":"Wet","note":null}"""
      execute(dataSource, "update operation set payload = ? where id = ?", carePayload, careOperation.id.value)

      operationStore.getOperation(careOperation.id) match
        case GetOperationResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid stored operation payload: DecodingFailure at .actions[0]: invalid action: Unknown")
        case other => fail(s"expected corrupt care operation, got $other")

  test("should amend a repot without changing the plant"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val oldSubstrate = sand3to5Substrate
      val operation    = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(oldSubstrate, none))
      val newSubstrate = lecaSubstrate
      val amended      = OperationDetails.Repot(newSubstrate, maybeNote = none)
      assertEquals(operationStore.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val edited = operationStore.updateOperation(operation.id, amended, maybePlantSubstrate = None)
      val plant  = plantStore.getPlant(PlantId("p1"))

      assertEquals(edited, EditOperationResult.Edited(operation.copy(details = amended)))
      assertEquals(plant, GetPlantResult.Read(Plant(PlantId("p1"), defaultPlantDetails, java.time.Instant.EPOCH)))

  test("should distinguish a removed operation from one that was already absent"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val original = Operation(OperationId("o1"), PlantId("p1"), date, care)
      assertEquals(operationStore.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))

      val firstRemove  = operationStore.removeOperation(original.id)
      val afterRemove  = operationStore.getOperation(original.id)
      val secondRemove = operationStore.removeOperation(original.id)

      assertEquals(firstRemove, RemoveOperationResult.Removed)
      assertEquals(afterRemove, GetOperationResult.RecordMissing)
      assertEquals(secondRemove, RemoveOperationResult.OperationMissing)

  test("should write an operation and the supplied plant substrate"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val repot = OperationDetails.Repot(sand3to5Substrate, none)

      val result = operationStore.addOperation(Operation(OperationId("o1"), PlantId("p1"), date, repot), repot.substrate.some)

      assertEquals(result, AddOperationResult.Logged(OperationId("o1")))
      val expected = GetPlantResult.Read(Plant(PlantId("p1"), defaultPlantDetails.copy(substrate = sand3to5Substrate), java.time.Instant.EPOCH))
      assertEquals(plantStore.getPlant(PlantId("p1")), expected)

  test("should roll back an operation insert when the substrate update fails"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      rejectSubstrateUpdates(dataSource)
      val repot     = OperationDetails.Repot(lecaSubstrate, none)
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, repot)

      operationStore.addOperation(operation, repot.substrate.some) match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")
      assertEquals(operationStore.getOperation(operation.id), GetOperationResult.RecordMissing)

  test("should update an operation and the supplied plant substrate"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val original = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(sand3to5Substrate, none))
      val amended  = OperationDetails.Repot(lecaSubstrate, none)
      assertEquals(operationStore.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))

      val result = operationStore.updateOperation(original.id, amended, amended.substrate.some)

      assertEquals(result, EditOperationResult.Edited(original.copy(details = amended)))
      val updatedPlant = Plant(PlantId("p1"), defaultPlantDetails.copy(substrate = lecaSubstrate), java.time.Instant.EPOCH)
      assertEquals(plantStore.getPlant(updatedPlant.id), GetPlantResult.Read(updatedPlant))

  test("should roll back an operation edit when the substrate update fails"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val original = Operation(OperationId("o1"), PlantId("p1"), date, OperationDetails.Repot(sand3to5Substrate, none))
      val amended  = OperationDetails.Repot(lecaSubstrate, none)
      assertEquals(operationStore.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))
      rejectSubstrateUpdates(dataSource)

      operationStore.updateOperation(original.id, amended, amended.substrate.some) match
        case EditOperationResult.EditFailed(_) => ()
        case other                             => fail(s"expected EditFailed, got $other")
      assertEquals(operationStore.getOperation(original.id), GetOperationResult.Read(original))

  private def rejectSubstrateUpdates(dataSource: javax.sql.DataSource): Unit =
    execute(dataSource, "create trigger reject_substrate before update of substrate on plant begin select raise(abort, 'rejected'); end")

  test("should fail when edited operation metadata is corrupt"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val payload = """{"actions":[],"moisture":"Wet","note":null}"""
      execute(dataSource, insertQuery, "o1", "p1", "today", "Care", payload)

      operationStore.updateOperation(OperationId("o1"), care, maybePlantSubstrate = None) match
        case EditOperationResult.EditFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, "invalid stored operation date: today")
        case other                                                      => fail(s"expected corrupt edited care operation, got $other")

  test("should report a logging failure when the referenced plant is unknown"):
    Using.resource(openStoreResource): resource =>
      val missing = Operation(OperationId("o1"), PlantId("no-such-plant"), date, care)

      resource.operationStore.addOperation(missing, maybePlantSubstrate = None) match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")

  test("should report a logging failure when the write is rejected"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, care)

      val firstWrite     = operationStore.addOperation(operation, maybePlantSubstrate = None)
      val duplicateWrite = operationStore.addOperation(operation, maybePlantSubstrate = None)

      assertEquals(firstWrite, AddOperationResult.Logged(operation.id))
      duplicateWrite match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")

  test("should report a missing operation when editing an unknown id"):
    Using.resource(openStoreResource): resource =>
      val edited = resource.operationStore.updateOperation(OperationId("nope"), care, maybePlantSubstrate = None)
      assertEquals(edited, EditOperationResult.OperationMissing)

  test("should reject an attempted change to a stored operation's kind"):
    Using.resource(openStoreResource): resource =>
      seedPlant(resource.dataSource, id = "p1")
      val store    = resource.operationStore
      val original = Operation(OperationId("o1"), PlantId("p1"), date, care)
      assertEquals(store.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))
      val repot = OperationDetails.Repot(lecaSubstrate, none)

      val edited = store.updateOperation(original.id, repot, repot.substrate.some)

      assertEquals(edited, EditOperationResult.OperationTypeMismatch)
      assertEquals(store.getOperation(original.id), GetOperationResult.Read(original))

  test("should edit an existing care operation without changing plant substrate"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, care)
      val amended   = OperationDetails.Care(care.actions, care.pesticides, MoistureLevel.Dry, none)
      assertEquals(operationStore.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val edited = operationStore.updateOperation(operation.id, amended, maybePlantSubstrate = None)
      val plant  = plantStore.getPlant(PlantId("p1"))

      assertEquals(edited, EditOperationResult.Edited(operation.copy(details = amended)))
      assertEquals(plant, GetPlantResult.Read(Plant(PlantId("p1"), defaultPlantDetails, java.time.Instant.EPOCH)))

  test("should report write failures for operations when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val operationStore = resource.operationStore
      seedPlant(dataSource, id = "p1")
      val operation = Operation(OperationId("o1"), PlantId("p1"), date, care)
      assertEquals(operationStore.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))
      val readOnlyStore = SqliteOperationStore.make(Transactor(dataSource, connectionConfig = makeReadOnly))

      readOnlyStore.updateOperation(operation.id, care, maybePlantSubstrate = None) match
        case EditOperationResult.EditFailed(_) => ()
        case other                             => fail(s"expected EditFailed, got $other")
      readOnlyStore.addOperation(operation.copy(id = OperationId("o2")), maybePlantSubstrate = None) match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")
      readOnlyStore.removeOperation(operation.id) match
        case RemoveOperationResult.RemoveFailed(_) => ()
        case other                                 => fail(s"expected RemoveFailed, got $other")

  test("should return read failures for operations when the schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val operationStore = SqliteOperationStore.make(connection.transactor)
      operationStore.getOperations(PlantId("p1"), fullWindow) match
        case GetOperationsResult.ReadFailed(_) => ()
        case other                             => fail(s"expected ReadFailed, got $other")
      operationStore.getOperation(OperationId("o1")) match
        case GetOperationResult.ReadFailed(_) => ()
        case other                            => fail(s"expected ReadFailed, got $other")
      operationStore.getLatestRepot(PlantId("p1")) match
        case GetLatestRepotResult.ReadFailed(_) => ()
        case other                              => fail(s"expected ReadFailed, got $other")
      operationStore.getOperationDateRange(PlantId("p1")) match
        case GetOperationDateRangeResult.ReadFailed(_) => ()
        case other                                     => fail(s"expected ReadFailed, got $other")

  final private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      plantStore: PlantStore,
      operationStore: OperationStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, SqlitePlantStore.make(connection.transactor), SqliteOperationStore.make(connection.transactor))

  private def readQueryString(dataSource: DataSource, sql: String, parameters: String*) =
    val connection = dataSource.getConnection()
    try
      val statement = connection.prepareStatement(sql)
      try
        parameters.zipWithIndex.foreach((parameter, index) => statement.setString(index + 1, parameter))
        val result = statement.executeQuery()
        try
          assert(result.next(), s"expected query to return a row: $sql")
          result.getString(1)
        finally result.close()
      finally statement.close()
    finally connection.close()

  private def seedPlant(source: DataSource, id: String, status: PlantStatus = PlantStatus.Active): Unit =
    val substrate = s"""[{"component":"${perliteId.value}","share":100}]"""
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus lyrata', 'Balcony', ?, ?, ?)",
      id,
      status.toString,
      substrate,
      sqliteInstant.format(Instant.EPOCH)
    )
