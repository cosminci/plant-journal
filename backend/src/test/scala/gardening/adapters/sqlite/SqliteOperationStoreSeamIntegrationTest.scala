package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.usecases.operations.OperationStore.*
import gardening.usecases.plants.PlantStore.ReadPlantResult
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteOperationStoreSeamIntegrationTest extends FunSuite:

  test("should round-trip a care operation without changing plant substrate"):
    val plantId      = PlantId("fern")
    val component    = SubstrateComponentId(buildUuid(3))
    val substrate    = buildSubstrate(component)
    val plantDetails = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), substrate, PlantStatus.Active)
    val plant        = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)
    val care         = OperationDetails.Care(
      actions = Set(ActionType.Watered, ActionType.Fertilized),
      pesticides = Set(PesticideId(buildUuid(13)), PesticideId(buildUuid(17))),
      moisture = MoistureLevel.Wet,
      maybeNote = Note("a little dry").some
    )
    val operation = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = component)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)

      val addResult   = store.addOperation(operation, maybePlantSubstrate = None)
      val storedKind  = readStoredKind(database.dataSource, operation.id)
      val readResult  = store.getOperation(operation.id)
      val plantResult = plantStore.read(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(storedKind, "Care")
      assertEquals(readResult, GetOperationResult.Read(operation))
      assertEquals(plantResult, ReadPlantResult.Found(plant))

  test("should persist a repot without changing the plant when no substrate is supplied"):
    val plantId      = PlantId("fern")
    val component    = SubstrateComponentId(buildUuid(3))
    val substrate    = buildSubstrate(component)
    val plantDetails = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), substrate, PlantStatus.Active)
    val plant        = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)
    val repot        = OperationDetails.Repot(buildSubstrate(SubstrateComponentId(buildUuid(5))), maybeNote = Note("new mix").some)
    val operation    = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = component)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)

      val addResult   = store.addOperation(operation, maybePlantSubstrate = None)
      val storedKind  = readStoredKind(database.dataSource, operation.id)
      val readResult  = store.getOperation(operation.id)
      val plantResult = plantStore.read(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(storedKind, "Repot")
      assertEquals(readResult, GetOperationResult.Read(operation))
      assertEquals(plantResult, ReadPlantResult.Found(plant))

  test("should write an operation and the supplied plant substrate"):
    val plantId       = PlantId("fern")
    val oldComponent  = SubstrateComponentId(buildUuid(3))
    val substrate     = buildSubstrate(SubstrateComponentId(buildUuid(5)))
    val repot         = OperationDetails.Repot(substrate, maybeNote = None)
    val operation     = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)
    val plantDetails  = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), substrate, PlantStatus.Active)
    val expectedPlant = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = oldComponent)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)

      val addResult   = store.addOperation(operation, maybePlantSubstrate = substrate.some)
      val readResult  = store.getOperation(operation.id)
      val plantResult = plantStore.read(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(readResult, GetOperationResult.Read(operation))
      assertEquals(plantResult, ReadPlantResult.Found(expectedPlant))

  test("should report the latest repot ignoring care history, with an identifier tie-breaker"):
    val plantId       = PlantId("fern")
    val otherPlant    = PlantId("no-repots")
    val date          = Instant.parse("2026-01-01T00:00:00Z")
    val repotDate     = date.plusSeconds(60)
    val care          = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val newerCare     = Operation(OperationId("o0"), plantId, date.plusSeconds(120), care)
    val careOnly      = Operation(OperationId("care-only"), otherPlant, date, care)
    val olderDetails  = OperationDetails.Repot(buildSubstrate(SubstrateComponentId(buildUuid(5))), maybeNote = None)
    val tiedDetails   = OperationDetails.Repot(buildSubstrate(SubstrateComponentId(buildUuid(7))), maybeNote = None)
    val latestDetails = OperationDetails.Repot(buildSubstrate(SubstrateComponentId(buildUuid(3))), maybeNote = None)
    val olderRepot    = Operation(OperationId("o1"), plantId, date, olderDetails)
    val tiedRepot     = Operation(OperationId("o2"), plantId, repotDate, tiedDetails)
    val latestRepot   = Operation(OperationId("o3"), plantId, repotDate, latestDetails)
    val operations    = List(newerCare, careOnly, olderRepot, tiedRepot, latestRepot)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      seedPlant(database.dataSource, otherPlant)
      val store = SqliteOperationStore.make(database.transactor)
      operations.foreach: operation =>
        assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val repottedPlantResult   = store.getLatestRepot(plantId)
      val unrepottedPlantResult = store.getLatestRepot(otherPlant)
      val unknownPlantResult    = store.getLatestRepot(PlantId("no-such-plant"))

      assertEquals(repottedPlantResult, GetLatestRepotResult.Found(latestRepot))
      assertEquals(unrepottedPlantResult, GetLatestRepotResult.NotRecorded)
      assertEquals(unknownPlantResult, GetLatestRepotResult.NotRecorded)

  test("should edit a care operation without changing plant substrate"):
    val plantId      = PlantId("fern")
    val component    = SubstrateComponentId(buildUuid(3))
    val substrate    = buildSubstrate(component)
    val plantDetails = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), substrate, PlantStatus.Active)
    val plant        = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)
    val care         = OperationDetails.Care(
      actions = Set(ActionType.Watered, ActionType.Fertilized),
      pesticides = Set.empty,
      moisture = MoistureLevel.Wet,
      maybeNote = Note("a little dry").some
    )
    val operation      = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)
    val revisedDetails = care.copy(moisture = MoistureLevel.Dry, maybeNote = None)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = component)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val editResult  = store.updateOperation(operation.id, revisedDetails, maybePlantSubstrate = None)
      val plantResult = plantStore.read(plantId)

      assertEquals(editResult, EditOperationResult.Edited(operation.copy(details = revisedDetails)))
      assertEquals(plantResult, ReadPlantResult.Found(plant))

  test("should amend a repot without changing the plant when no substrate is supplied"):
    val plantId        = PlantId("fern")
    val component      = SubstrateComponentId(buildUuid(3))
    val plantSubstrate = buildSubstrate(component)
    val plantDetails   = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), plantSubstrate, PlantStatus.Active)
    val plant          = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)
    val oldSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(5)))
    val newSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(7)))
    val repot          = OperationDetails.Repot(oldSubstrate, maybeNote = None)
    val operation      = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)
    val revisedDetails = OperationDetails.Repot(newSubstrate, maybeNote = None)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = component)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val editResult  = store.updateOperation(operation.id, revisedDetails, maybePlantSubstrate = None)
      val plantResult = plantStore.read(plantId)

      assertEquals(editResult, EditOperationResult.Edited(operation.copy(details = revisedDetails)))
      assertEquals(plantResult, ReadPlantResult.Found(plant))

  test("should update an operation and the supplied plant substrate"):
    val plantId        = PlantId("fern")
    val oldComponent   = SubstrateComponentId(buildUuid(3))
    val oldSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(5)))
    val newSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(7)))
    val repot          = OperationDetails.Repot(oldSubstrate, maybeNote = None)
    val original       = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)
    val revisedDetails = OperationDetails.Repot(newSubstrate, maybeNote = None)
    val plantDetails   = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), newSubstrate, PlantStatus.Active)
    val expectedPlant  = Plant(plantId, plantDetails, registeredAt = Instant.EPOCH)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = oldComponent)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)
      assertEquals(store.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))

      val editResult  = store.updateOperation(original.id, revisedDetails, maybePlantSubstrate = newSubstrate.some)
      val readResult  = store.getOperation(original.id)
      val plantResult = plantStore.read(plantId)

      val expected = original.copy(details = revisedDetails)
      assertEquals(editResult, EditOperationResult.Edited(expected))
      assertEquals(readResult, GetOperationResult.Read(expected))
      assertEquals(plantResult, ReadPlantResult.Found(expectedPlant))

  test("should distinguish a removed operation from one that was already absent"):
    val plantId   = PlantId("fern")
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val operation = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store = SqliteOperationStore.make(database.transactor)
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

      val initialRemoveResult  = store.removeOperation(operation.id)
      val readResult           = store.getOperation(operation.id)
      val repeatedRemoveResult = store.removeOperation(operation.id)

      assertEquals(initialRemoveResult, RemoveOperationResult.Removed)
      assertEquals(readResult, GetOperationResult.RecordMissing)
      assertEquals(repeatedRemoveResult, RemoveOperationResult.OperationMissing)

  test("should round-trip a care observation without actions"):
    val plantId     = PlantId("fern")
    val care        = OperationDetails.Care(actions = Set.empty, pesticides = Set.empty, moisture = MoistureLevel.Wet, maybeNote = None)
    val observation = Operation(OperationId("observation"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store = SqliteOperationStore.make(database.transactor)

      val addResult  = store.addOperation(observation, maybePlantSubstrate = None)
      val readResult = store.getOperation(observation.id)

      assertEquals(addResult, AddOperationResult.Logged(observation.id))
      assertEquals(readResult, GetOperationResult.Read(observation))

  test("should return no operation for an unknown id"):
    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val store = SqliteOperationStore.make(database.transactor)

      val readResult = store.getOperation(OperationId("missing"))

      assertEquals(readResult, GetOperationResult.RecordMissing)

  test("should report a missing operation when editing an unknown id"):
    val care = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val store = SqliteOperationStore.make(database.transactor)

      val editResult = store.updateOperation(OperationId("missing"), care, maybePlantSubstrate = None)

      assertEquals(editResult, EditOperationResult.OperationMissing)

  test("should reject an attempted change to a stored operation's kind"):
    val plantId   = PlantId("fern")
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val original  = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)
    val substrate = buildSubstrate(SubstrateComponentId(buildUuid(7)))
    val repot     = OperationDetails.Repot(substrate, maybeNote = None)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store = SqliteOperationStore.make(database.transactor)
      assertEquals(store.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))

      val editResult = store.updateOperation(original.id, repot, maybePlantSubstrate = substrate.some)
      val readResult = store.getOperation(original.id)

      assertEquals(editResult, EditOperationResult.OperationTypeMismatch)
      assertEquals(readResult, GetOperationResult.Read(original))

  test("should roll back an operation insert when the substrate update fails"):
    val plantId   = PlantId("fern")
    val substrate = buildSubstrate(SubstrateComponentId(buildUuid(7)))
    val repot     = OperationDetails.Repot(substrate, maybeNote = None)
    val operation = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      rejectSubstrateUpdates(source)
      val store = SqliteOperationStore.make(database.transactor)

      val addResult  = store.addOperation(operation, maybePlantSubstrate = substrate.some)
      val readResult = store.getOperation(operation.id)

      addResult match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")
      assertEquals(readResult, GetOperationResult.RecordMissing)

  test("should roll back an operation edit when the substrate update fails"):
    val plantId        = PlantId("fern")
    val oldSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(5)))
    val newSubstrate   = buildSubstrate(SubstrateComponentId(buildUuid(7)))
    val repot          = OperationDetails.Repot(oldSubstrate, maybeNote = None)
    val original       = Operation(OperationId("repot"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), repot)
    val revisedDetails = OperationDetails.Repot(newSubstrate, maybeNote = None)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store = SqliteOperationStore.make(database.transactor)
      assertEquals(store.addOperation(original, maybePlantSubstrate = None), AddOperationResult.Logged(original.id))
      rejectSubstrateUpdates(source)

      val editResult = store.updateOperation(original.id, revisedDetails, maybePlantSubstrate = newSubstrate.some)
      val readResult = store.getOperation(original.id)

      editResult match
        case EditOperationResult.EditFailed(_) => ()
        case other                             => fail(s"expected EditFailed, got $other")
      assertEquals(readResult, GetOperationResult.Read(original))

  test("should record nothing for a missing or archived plant"):
    val plantId = PlantId("ficus")
    val repot   = OperationDetails.Repot(buildSubstrate(SubstrateComponentId(buildUuid(4))), maybeNote = None)
    val cases   = List[(maybeSeededStatus: Option[PlantStatus], expectedAdd: AddOperationResult)](
      (none, AddOperationResult.PlantMissing),
      (PlantStatus.Archived.some, AddOperationResult.PlantArchived)
    )
    cases.foreach: scenario =>
      Using.resource(openDatabase): database =>
        migrate(database.dataSource)
        scenario.maybeSeededStatus.foreach(status => seedPlant(database.dataSource, plantId, status = status))
        val store = SqliteOperationStore.make(database.transactor)

        val operation = Operation(OperationId("repot"), plantId, Instant.EPOCH, repot)

        val addResult  = store.addOperation(operation, maybePlantSubstrate = repot.substrate.some)
        val readResult = store.getOperation(operation.id)

        assertEquals(addResult, scenario.expectedAdd)
        assertEquals(readResult, GetOperationResult.RecordMissing)

  test("should report a logging failure when an operation id already exists"):
    val plantId   = PlantId("fern")
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val operation = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store            = SqliteOperationStore.make(database.transactor)
      val initialAddResult = store.addOperation(operation, maybePlantSubstrate = None)

      val duplicateAddResult = store.addOperation(operation, maybePlantSubstrate = None)

      assertEquals(initialAddResult, AddOperationResult.Logged(operation.id))
      duplicateAddResult match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")

  test("should reject unknown operation kinds and malformed JSON payloads"):
    val plantId          = PlantId("fern")
    val unknownId        = OperationId("unknown-kind")
    val malformedCareId  = OperationId("malformed-care")
    val malformedRepotId = OperationId("malformed-repot")
    val date             = Instant.parse("2026-01-01T00:00:00Z")
    val storedDate       = date.toString
    val laterStoredDate  = date.plusNanos(1).toString

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)

      val rejected = Vector(
        StoredOperation(unknownId, plantId, storedDate, kind = "Unknown", payload = "{}"),
        StoredOperation(malformedCareId, plantId, storedDate, kind = "Care", payload = "not-json"),
        StoredOperation(malformedRepotId, plantId, laterStoredDate, kind = "Repot", payload = "not-json")
      )

      rejected.foreach: row =>
        val failure = intercept[SQLException](insertStoredOperation(source, row))
        assert(failure.getMessage.contains("CHECK constraint failed"), s"expected SQLite to reject ${row.id.value}")

  test("should fail when stored operation data is corrupt"):
    val plantId   = PlantId("fern")
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val component = SubstrateComponentId(buildUuid(3))
    val repot     = Operation(OperationId("repot"), plantId, date, OperationDetails.Repot(buildSubstrate(component), maybeNote = None))
    val care      = OperationDetails.Care(
      actions = Set(ActionType.Watered, ActionType.Fertilized),
      pesticides = Set.empty,
      moisture = MoistureLevel.Wet,
      maybeNote = Note("a little dry").some
    )
    val careOperation = Operation(OperationId("care"), plantId, date.minusNanos(1), care)
    val repotPayload  = s"""{"substrate":[{"component":"${component.value}","share":60},{"component":"${component.value}","share":60}]}"""
    val carePayload   = """{"actions":["Unknown"],"pesticides":[],"moisture":"Wet","note":null}"""
    val invalidRepot  = "invalid stored operation payload: DecodingFailure at .substrate: DuplicateComponent"
    val invalidCare   = "invalid stored operation payload: DecodingFailure at .actions[0]: invalid action: Unknown"

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store = SqliteOperationStore.make(database.transactor)
      assertEquals(store.addOperation(repot, maybePlantSubstrate = None), AddOperationResult.Logged(repot.id))
      assertEquals(store.addOperation(careOperation, maybePlantSubstrate = None), AddOperationResult.Logged(careOperation.id))
      execute(source, "update operation set payload = ? where id = ?", repotPayload, repot.id.value)
      execute(source, "update operation set payload = ? where id = ?", carePayload, careOperation.id.value)

      val repotResult       = store.getOperation(repot.id)
      val latestRepotResult = store.getLatestRepot(plantId)
      val careResult        = store.getOperation(careOperation.id)

      repotResult match
        case GetOperationResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                     => fail(s"expected corrupt operation, got $other")
      latestRepotResult match
        case GetLatestRepotResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                       => fail(s"expected corrupt latest repot, got $other")
      careResult match
        case GetOperationResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidCare)
        case other                                                     => fail(s"expected corrupt care operation, got $other")

  test("should fail when edited operation metadata is corrupt"):
    val plantId     = PlantId("fern")
    val operationId = OperationId("care")
    val care        = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store   = SqliteOperationStore.make(database.transactor)
      val payload = """{"actions":[],"moisture":"Wet","note":null}"""
      insertStoredOperation(source, StoredOperation(operationId, plantId, date = "today", kind = "Care", payload = payload))

      val editResult = store.updateOperation(operationId, care, maybePlantSubstrate = None)

      editResult match
        case EditOperationResult.EditFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, "invalid stored operation date: today")
        case other                                                      => fail(s"expected corrupt edited care operation, got $other")

  test("should report write failures for operations when the database is read-only"):
    val plantId   = PlantId("fern")
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val operation = Operation(OperationId("care"), plantId, date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store = SqliteOperationStore.make(database.transactor)
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))
      val readOnly = SqliteOperationStore.make(Transactor(source, connectionConfig = makeReadOnly))

      val editResult   = readOnly.updateOperation(operation.id, care, maybePlantSubstrate = None)
      val addResult    = readOnly.addOperation(operation.copy(id = OperationId("second-care")), maybePlantSubstrate = None)
      val removeResult = readOnly.removeOperation(operation.id)

      editResult match
        case EditOperationResult.EditFailed(_) => ()
        case other                             => fail(s"expected EditFailed, got $other")
      addResult match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")
      removeResult match
        case RemoveOperationResult.RemoveFailed(_) => ()
        case other                                 => fail(s"expected RemoveFailed, got $other")

  test("should return read failures for operations when the schema is unavailable"):
    val plantId = PlantId("fern")

    Using.resource(openDatabase): database =>
      val store = SqliteOperationStore.make(database.transactor)

      val operationResult   = store.getOperation(OperationId("care"))
      val latestRepotResult = store.getLatestRepot(plantId)

      operationResult match
        case GetOperationResult.ReadFailed(_) => ()
        case other                            => fail(s"expected ReadFailed, got $other")
      latestRepotResult match
        case GetLatestRepotResult.ReadFailed(_) => ()
        case other                              => fail(s"expected ReadFailed, got $other")

  private def openDatabase =
    Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))

  private def migrate(source: DataSource): Unit =
    val _ = Flyway.configure().dataSource(source).load().migrate()

  private def buildSubstrate(component: SubstrateComponentId) =
    Substrate.of(List(SubstratePart(component, share = 100))).getOrElse(fail("invalid substrate"))

  private def seedPlant(
      source: DataSource,
      id: PlantId,
      component: SubstrateComponentId = SubstrateComponentId(buildUuid(3)),
      status: PlantStatus = PlantStatus.Active
  ): Unit =
    val substrate = s"""[{"component":"${component.value}","share":100}]"""
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus lyrata', 'Balcony', ?, ?, ?)",
      id.value,
      status.productPrefix,
      substrate,
      sqliteInstant.format(Instant.EPOCH)
    )

  private def readStoredKind(source: DataSource, operation: OperationId) =
    Using.Manager { use =>
      val connection = use(source.getConnection())
      val statement  = use(connection.prepareStatement("select kind from operation where id = ?"))
      statement.setString(1, operation.value)
      val result = use(statement.executeQuery())
      assert(result.next(), s"expected stored operation ${operation.value}")
      result.getString(1)
    }.fold(reason => fail("could not read stored operation kind", reason), identity)

  final private case class StoredOperation(id: OperationId, plant: PlantId, date: String, kind: String, payload: String)

  private def insertStoredOperation(source: DataSource, row: StoredOperation): Unit =
    val statement = "insert into operation (id, plant_id, date, kind, payload, is_watering) values (?, ?, ?, ?, ?, 0)"
    execute(source, statement, row.id.value, row.plant.value, row.date, row.kind, row.payload)

  private def rejectSubstrateUpdates(source: DataSource): Unit =
    execute(source, "create trigger reject_substrate before update of substrate on plant begin select raise(abort, 'rejected'); end")
