package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.adapters.sqlite.SqliteHelpers.makeReadOnly
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.ports.OperationStore.*
import gardening.ports.PlantStore
import gardening.ports.PlantStore.ReadPlantResult
import gardening.ports.PlantStore.UpdatePlantResult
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
    val window    = OperationWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, component = component)
      val store      = SqliteOperationStore.make(database.transactor)
      val plantStore = SqlitePlantStore.make(database.transactor)

      val addResult   = store.addOperation(operation, maybePlantSubstrate = None)
      val storedKind  = readStoredKind(database.dataSource, operation.id)
      val pageResult  = store.getOperations(plantId, window)
      val plantResult = plantStore.read(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(storedKind, "Care")
      assertEquals(pageResult, GetOperationsResult.Read(OperationPage(Vector(operation), hasNextPage = false)))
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

  test("should page operations by timestamp descending with an identifier tie-breaker"):
    val plantId    = PlantId("fern")
    val date       = Instant.parse("2026-01-01T00:00:00Z")
    val care       = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val first      = Operation(OperationId("o1"), plantId, date, care)
    val second     = Operation(OperationId("o2"), plantId, date.plusMillis(100), care)
    val third      = Operation(OperationId("o3"), plantId, date.plusNanos(100_500_000), care)
    val fourth     = Operation(OperationId("o4"), plantId, third.date, care)
    val operations = Vector(first, second, third, fourth)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store      = SqliteOperationStore.make(database.transactor)
      val addResults = operations.map(operation => store.addOperation(operation, maybePlantSubstrate = None))

      val firstPageResult  = store.getOperations(plantId, OperationWindow(offset = 0, size = 3))
      val secondPageResult = store.getOperations(plantId, OperationWindow(offset = 3, size = 3))
      val finalPageResult  = store.getOperations(plantId, OperationWindow(offset = 4, size = 3))

      val expectedFirst  = GetOperationsResult.Read(OperationPage(Vector(fourth, third, second), hasNextPage = true))
      val expectedSecond = GetOperationsResult.Read(OperationPage(Vector(first), hasNextPage = false))
      val expectedFinal  = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false))
      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(firstPageResult, expectedFirst)
      assertEquals(secondPageResult, expectedSecond)
      assertEquals(finalPageResult, expectedFinal)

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
      val pageResult = store.getOperations(plantId, OperationWindow(offset = 0, size = 10))

      assertEquals(addResult, AddOperationResult.Logged(observation.id))
      assertEquals(pageResult, GetOperationsResult.Read(OperationPage(Vector(observation), hasNextPage = false)))

  test("should read earliest and latest dates across all archived operations without decoding history"):
    val plantId        = PlantId("archived")
    val otherPlant     = PlantId("other")
    val date           = Instant.parse("2026-01-01T00:00:00Z")
    val earliest       = date.minusSeconds(60)
    val latest         = date.plusSeconds(60)
    val care           = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val recorded       = Vector.tabulate(12)(index => Operation(OperationId(s"a-$index"), plantId, date.plusSeconds(index.toLong), care))
    val first          = Operation(OperationId("first"), plantId, earliest, care)
    val last           = Operation(OperationId("last"), plantId, latest, care)
    val otherOperation = Operation(OperationId("other"), otherPlant, date.plusSeconds(9999), care)
    val operations     = recorded :+ first :+ last

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      seedPlant(source, otherPlant)
      val store               = SqliteOperationStore.make(database.transactor)
      val plantStore          = SqlitePlantStore.make(database.transactor)
      val addResults          = operations.map(operation => store.addOperation(operation, maybePlantSubstrate = None))
      val otherPlantAddResult = store.addOperation(otherOperation, maybePlantSubstrate = None)
      val archiveResult       = archivePlant(plantStore, plantId)
      execute(source, "update operation set payload = '{\"malformed\":true}' where id = ?", "a-5")

      val rangeResult        = store.getOperationDateRange(plantId)
      val unknownPlantResult = store.getOperationDateRange(PlantId("missing"))

      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(otherPlantAddResult, AddOperationResult.Logged(otherOperation.id))
      assertEquals(archiveResult, UpdatePlantResult.Updated)
      assertRecordedRange(rangeResult, first = earliest, last = latest)
      assertEquals(unknownPlantResult, GetOperationDateRangeResult.PlantMissing)

  test("should show the same first and last date for one recorded operation"):
    val plantId   = PlantId("single")
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val operation = Operation(OperationId("single"), plantId, date, care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId)
      val store         = SqliteOperationStore.make(database.transactor)
      val plantStore    = SqlitePlantStore.make(database.transactor)
      val addResult     = store.addOperation(operation, maybePlantSubstrate = None)
      val archiveResult = archivePlant(plantStore, plantId)

      val rangeResult = store.getOperationDateRange(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(archiveResult, UpdatePlantResult.Updated)
      assertRecordedRange(rangeResult, first = date, last = date)

  test("should order archived care dates by instant across timestamp precisions"):
    val plantId  = PlantId("archived")
    val earliest = Instant.parse("2026-01-01T00:00:00Z")
    val latest   = Instant.parse("2026-01-01T00:00:00.001Z")
    val care     = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val first    = Operation(OperationId("first"), plantId, earliest, care)
    val last     = Operation(OperationId("last"), plantId, earliest, care)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store          = SqliteOperationStore.make(database.transactor)
      val plantStore     = SqlitePlantStore.make(database.transactor)
      val firstAddResult = store.addOperation(first, maybePlantSubstrate = None)
      val lastAddResult  = store.addOperation(last, maybePlantSubstrate = None)
      val archiveResult  = archivePlant(plantStore, plantId)
      execute(source, "update operation set date = '2026-01-01T00:00:00Z' where id = ?", first.id.value)
      execute(source, "update operation set date = '2026-01-01T00:00:00.001Z' where id = ?", last.id.value)

      val rangeResult = store.getOperationDateRange(plantId)

      assertEquals(firstAddResult, AddOperationResult.Logged(first.id))
      assertEquals(lastAddResult, AddOperationResult.Logged(last.id))
      assertEquals(archiveResult, UpdatePlantResult.Updated)
      assertRecordedRange(rangeResult, first = earliest, last = latest)

  test("should return an empty date range for a plant without operations"):
    val plantId = PlantId("archived")

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, status = PlantStatus.Archived)
      val store = SqliteOperationStore.make(database.transactor)

      val rangeResult = store.getOperationDateRange(plantId)

      assertEquals(rangeResult, GetOperationDateRangeResult.Read(OperationDateRange.Empty))

  test("should return no operation for an unknown id"):
    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val store = SqliteOperationStore.make(database.transactor)

      val readResult = store.getOperation(OperationId("missing"))
      val pageResult = store.getOperations(PlantId("missing"), OperationWindow(offset = 0, size = 10))

      assertEquals(readResult, GetOperationResult.RecordMissing)
      assertEquals(pageResult, GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)))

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

  test("should report a logging failure when the referenced plant is unknown"):
    val care      = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val operation = Operation(OperationId("care"), PlantId("no-such-plant"), date = Instant.parse("2026-01-01T00:00:00Z"), care)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val store = SqliteOperationStore.make(database.transactor)

      val addResult = store.addOperation(operation, maybePlantSubstrate = None)

      addResult match
        case AddOperationResult.LoggingFailed(_) => ()
        case other                               => fail(s"expected LoggingFailed, got $other")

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

      val unknownKind =
        intercept[SQLException](insertStoredOperation(source, unknownId, plantId, storedDate, kind = "Unknown", payload = "{}"))
      val malformedCare =
        intercept[SQLException](insertStoredOperation(source, malformedCareId, plantId, storedDate, kind = "Care", payload = "not-json"))
      val malformedRepot =
        intercept[SQLException](insertStoredOperation(source, malformedRepotId, plantId, laterStoredDate, kind = "Repot", payload = "not-json"))

      assert(unknownKind.getMessage.contains("CHECK constraint failed"))
      assert(malformedCare.getMessage.contains("CHECK constraint failed"))
      assert(malformedRepot.getMessage.contains("CHECK constraint failed"))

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

      val pageResult        = store.getOperations(plantId, OperationWindow(offset = 0, size = 10))
      val repotResult       = store.getOperation(repot.id)
      val latestRepotResult = store.getLatestRepot(plantId)
      val careResult        = store.getOperation(careOperation.id)

      pageResult match
        case GetOperationsResult.ReadFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, invalidRepot)
        case other                                                      => fail(s"expected corrupt operation page, got $other")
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
      insertStoredOperation(source, operationId, plantId, date = "today", kind = "Care", payload = payload)

      val editResult = store.updateOperation(operationId, care, maybePlantSubstrate = None)

      editResult match
        case EditOperationResult.EditFailed(DatabaseCorruption(reason)) => assertEquals(reason.getMessage, "invalid stored operation date: today")
        case other                                                      => fail(s"expected corrupt edited care operation, got $other")

  test("should report a malformed operation date instead of presenting a partial range"):
    val plantId    = PlantId("malformed")
    val date       = Instant.parse("2026-01-01T00:00:00Z")
    val malformed  = "2026-01-01T00:00:00BAD"
    val care       = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val first      = Operation(OperationId("first"), plantId, date.minusSeconds(60), care)
    val middle     = Operation(OperationId("middle"), plantId, date, care)
    val last       = Operation(OperationId("last"), plantId, date.plusSeconds(60), care)
    val operations = Vector(first, middle, last)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store      = SqliteOperationStore.make(database.transactor)
      val addResults = operations.map(operation => store.addOperation(operation, maybePlantSubstrate = None))
      execute(source, "update operation set date = ? where id = ?", malformed, middle.id.value)

      val rangeResult = store.getOperationDateRange(plantId)

      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      rangeResult match
        case GetOperationDateRangeResult.ReadFailed(reason) =>
          assertEquals(reason.getMessage, s"invalid stored operation date: $malformed")
        case other => fail(s"expected ReadFailed, got $other")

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

      val pageResult        = store.getOperations(plantId, OperationWindow(offset = 0, size = 10))
      val operationResult   = store.getOperation(OperationId("care"))
      val latestRepotResult = store.getLatestRepot(plantId)
      val rangeResult       = store.getOperationDateRange(plantId)

      pageResult match
        case GetOperationsResult.ReadFailed(_) => ()
        case other                             => fail(s"expected ReadFailed, got $other")
      operationResult match
        case GetOperationResult.ReadFailed(_) => ()
        case other                            => fail(s"expected ReadFailed, got $other")
      latestRepotResult match
        case GetLatestRepotResult.ReadFailed(_) => ()
        case other                              => fail(s"expected ReadFailed, got $other")
      rangeResult match
        case GetOperationDateRangeResult.ReadFailed(_) => ()
        case other                                     => fail(s"expected ReadFailed, got $other")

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
      status.toString,
      substrate,
      sqliteInstant.format(Instant.EPOCH)
    )

  private def archivePlant(store: PlantStore, plantId: PlantId) =
    val substrate       = buildSubstrate(SubstrateComponentId(buildUuid(3)))
    val archivedDetails = PlantDetails(Species("Ficus lyrata"), maybeNickname = None, Location("Balcony"), substrate, PlantStatus.Archived)
    store.update(Plant(plantId, archivedDetails, registeredAt = Instant.EPOCH))

  private def readStoredKind(source: DataSource, operation: OperationId) =
    Using.Manager { use =>
      val connection = use(source.getConnection())
      val statement  = use(connection.prepareStatement("select kind from operation where id = ?"))
      statement.setString(1, operation.value)
      val result = use(statement.executeQuery())
      assert(result.next(), s"expected stored operation ${operation.value}")
      result.getString(1)
    }.fold(reason => fail("could not read stored operation kind", reason), identity)

  private def insertStoredOperation(source: DataSource, operation: OperationId, plant: PlantId, date: String, kind: String, payload: String): Unit =
    val statement = "insert into operation (id, plant_id, date, kind, payload, is_watering) values (?, ?, ?, ?, ?, 0)"
    execute(source, statement, operation.value, plant.value, date, kind, payload)

  private def rejectSubstrateUpdates(source: DataSource): Unit =
    execute(source, "create trigger reject_substrate before update of substrate on plant begin select raise(abort, 'rejected'); end")

  private def assertRecordedRange(actual: GetOperationDateRangeResult, first: Instant, last: Instant): Unit =
    actual match
      case GetOperationDateRangeResult.Read(OperationDateRange.Recorded(earliest, latest)) =>
        assertEquals(earliest, first)
        assertEquals(latest, last)
      case other => fail(s"expected a recorded range, got $other")
