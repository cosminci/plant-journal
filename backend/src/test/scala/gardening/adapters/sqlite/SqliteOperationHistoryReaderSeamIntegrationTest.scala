package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.usecases.operations.OperationHistoryReader.*
import gardening.usecases.operations.OperationStore.AddOperationResult
import gardening.usecases.plants.PlantStore.ArchivePlantResult
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteOperationHistoryReaderSeamIntegrationTest extends FunSuite:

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
      val archiveResult       = plantStore.archive(plantId)
      execute(source, "update operation set payload = '{\"malformed\":true}' where id = ?", "a-5")

      val rangeResult        = store.dateRange(plantId)
      val unknownPlantResult = store.dateRange(PlantId("missing"))

      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(otherPlantAddResult, AddOperationResult.Logged(otherOperation.id))
      assertEquals(archiveResult, ArchivePlantResult.Archived)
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
      val archiveResult = plantStore.archive(plantId)

      val rangeResult = store.dateRange(plantId)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(archiveResult, ArchivePlantResult.Archived)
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
      val archiveResult  = plantStore.archive(plantId)
      execute(source, "update operation set date = '2026-01-01T00:00:00Z' where id = ?", first.id.value)
      execute(source, "update operation set date = '2026-01-01T00:00:00.001Z' where id = ?", last.id.value)

      val rangeResult = store.dateRange(plantId)

      assertEquals(firstAddResult, AddOperationResult.Logged(first.id))
      assertEquals(lastAddResult, AddOperationResult.Logged(last.id))
      assertEquals(archiveResult, ArchivePlantResult.Archived)
      assertRecordedRange(rangeResult, first = earliest, last = latest)

  test("should return an empty date range for a plant without operations"):
    val plantId = PlantId("archived")

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plantId, status = PlantStatus.Archived)
      val store = SqliteOperationStore.make(database.transactor)

      val rangeResult = store.dateRange(plantId)

      assertEquals(rangeResult, GetOperationDateRangeResult.Read(OperationDateRange.Empty))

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

      val firstPageResult  = store.list(plantId, OperationWindow(offset = 0, size = 3))
      val secondPageResult = store.list(plantId, OperationWindow(offset = 3, size = 3))
      val finalPageResult  = store.list(plantId, OperationWindow(offset = 4, size = 3))

      val expectedFirst  = GetOperationsResult.Read(OperationPage(Vector(fourth, third, second), hasNextPage = true))
      val expectedSecond = GetOperationsResult.Read(OperationPage(Vector(first), hasNextPage = false))
      val expectedFinal  = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false))
      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      assertEquals(firstPageResult, expectedFirst)
      assertEquals(secondPageResult, expectedSecond)
      assertEquals(finalPageResult, expectedFinal)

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

      val rangeResult = store.dateRange(plantId)

      assertEquals(addResults, operations.map(operation => AddOperationResult.Logged(operation.id)))
      rangeResult match
        case GetOperationDateRangeResult.ReadFailed(reason) =>
          assertEquals(reason.getMessage, s"invalid stored operation date: $malformed")
        case other => fail(s"expected ReadFailed, got $other")

  test("should return an empty page for a plant without operations"):
    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val store = SqliteOperationStore.make(database.transactor)

      val pageResult = store.list(PlantId("missing"), OperationWindow(offset = 0, size = 10))

      assertEquals(pageResult, GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)))

  test("should fail on stored operation data that does not decode"):
    val plantId = PlantId("fern")
    val care    = OperationDetails.Care(actions = Set(ActionType.Watered), pesticides = Set.empty, MoistureLevel.Wet, maybeNote = None)
    val payload = """{"actions":["Unknown"],"pesticides":[],"moisture":"Wet","note":null}"""

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plantId)
      val store     = SqliteOperationStore.make(database.transactor)
      val operation = Operation(OperationId("care"), plantId, Instant.parse("2026-01-01T00:00:00Z"), care)
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))
      execute(source, "update operation set payload = ? where id = ?", payload, operation.id.value)

      val pageResult = store.list(plantId, OperationWindow(offset = 0, size = 10))

      pageResult match
        case GetOperationsResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid stored operation payload: DecodingFailure at .actions[0]: invalid action: Unknown")
        case other => fail(s"expected corrupt operation page, got $other")

  test("should return read failures when the schema is unavailable"):
    val plantId = PlantId("fern")

    Using.resource(openDatabase): database =>
      val store = SqliteOperationStore.make(database.transactor)

      val pageResult  = store.list(plantId, OperationWindow(offset = 0, size = 10))
      val rangeResult = store.dateRange(plantId)

      pageResult match
        case GetOperationsResult.ReadFailed(_) => ()
        case other                             => fail(s"expected ReadFailed, got $other")
      rangeResult match
        case GetOperationDateRangeResult.ReadFailed(_) => ()
        case other                                     => fail(s"expected ReadFailed, got $other")

  private def openDatabase =
    Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))

  private def migrate(source: DataSource): Unit =
    val _ = Flyway.configure().dataSource(source).load().migrate()

  private def seedPlant(source: DataSource, id: PlantId, status: PlantStatus = PlantStatus.Active): Unit =
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus lyrata', 'Balcony', ?, ?, ?)",
      id.value,
      status.productPrefix,
      s"""[{"component":"${buildUuid(3)}","share":100}]""",
      sqliteInstant.format(Instant.EPOCH)
    )

  private def assertRecordedRange(actual: GetOperationDateRangeResult, first: Instant, last: Instant): Unit =
    actual match
      case GetOperationDateRangeResult.Read(OperationDateRange.Recorded(earliest, latest)) =>
        assertEquals(earliest, first)
        assertEquals(latest, last)
      case other => fail(s"expected a recorded range, got $other")
