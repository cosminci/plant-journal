package gardening.adapters.sqlite

import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.operations.*
import gardening.domain.plants.PlantStatus
import gardening.usecases.attention.PlantAttentionReader
import gardening.usecases.attention.PlantAttentionReader.{ListAttentionPlantsResult, ReadWateringsResult}
import gardening.usecases.operations.OperationStore
import gardening.usecases.operations.OperationStore.AddOperationResult
import gardening.usecases.plants.PlantStore
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqlitePlantAttentionReaderSeamIntegrationTest extends FunSuite:

  private val perliteId = SubstrateComponentId(buildUuid(3))

  private val date      = Instant.parse("2026-01-01T00:00:00Z")
  private val unbounded = WateringWindow(maybeFromInclusive = None, maybeUntilExclusive = None)

  private val care = OperationDetails.Care(Set(ActionType.Watered, ActionType.Fertilized), Set.empty, MoistureLevel.Wet, Note("a little dry").some)

  test("should return no attention samples when none have been seeded"):
    Using.resource(openStoreResource): resource =>
      assertEquals(resource.plantStore.listActivePlants(), ListAttentionPlantsResult.Read(Vector.empty))

  test("should return the latest waterings for the requested plant up to the sample limit"):
    Using.resource(openStoreResource): resource =>
      val plant = PlantId(buildUuid(1).toString)
      val other = PlantId(buildUuid(2).toString)
      seedPlant(resource.dataSource, id = plant.value)
      seedPlant(resource.dataSource, id = other.value)
      val waterings = Vector.tabulate(22): index =>
        Operation(OperationId(buildUuid(index + 1L).toString), plant, date.plusSeconds(index.toLong), care)
      val otherWatering = Operation(OperationId(buildUuid(23).toString), other, date.plusSeconds(40), care)
      val pruning       = care.copy(actions = Set(ActionType.Pruned, ActionType.Showered))
      val nonWatering   = Operation(OperationId(buildUuid(24).toString), plant, date.plusSeconds(30), pruning)
      seedOperations(resource.operationStore, waterings :+ otherWatering :+ nonWatering)

      val result = resource.plantStore.readWaterings(plant, unbounded, 20)

      assertEquals(result, ReadWateringsResult.Read(waterings.reverse.take(20).map(_.date)))

  test("should include waterings at the window start and exclude waterings at the end"):
    Using.resource(openStoreResource): resource =>
      val plant = PlantId(buildUuid(1).toString)
      seedPlant(resource.dataSource, id = plant.value)
      val waterings = Vector.tabulate(4): index =>
        Operation(OperationId(buildUuid(index + 1L).toString), plant, date.plusSeconds(index.toLong), care)
      seedOperations(resource.operationStore, waterings)
      val window = WateringWindow(date.plusSeconds(1).some, date.plusSeconds(3).some)

      val result = resource.plantStore.readWaterings(plant, window, 20)

      assertEquals(result, ReadWateringsResult.Read(Vector(date.plusSeconds(2), date.plusSeconds(1))))

  test("should report malformed watering dates through the attention read"):
    Using.resource(openStoreResource): resource =>
      val dataSource     = resource.dataSource
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      val plant          = PlantId(buildUuid(1).toString)
      seedPlant(dataSource, id = plant.value)
      val watering  = Operation(OperationId(buildUuid(1).toString), plant, date, care)
      val addResult = operationStore.addOperation(watering, maybePlantSubstrate = None)
      execute(dataSource, "update operation set date = 'today' where id = ?", watering.id.value)
      val readResult = plantStore.readWaterings(watering.plantId, unbounded, 20)

      assertEquals(addResult, AddOperationResult.Logged(watering.id))
      readResult match
        case ReadWateringsResult.ReadFailed(reason) =>
          assertEquals(reason.getMessage, "invalid stored timestamp: today")
        case other => fail(s"expected ReadFailed, got $other")

  test("should exclude archived plants from the attention read"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val plantStore = resource.plantStore
      val active     = PlantId(buildUuid(1).toString)
      val archived   = PlantId(buildUuid(2).toString)
      seedPlant(dataSource, id = active.value)
      seedPlant(dataSource, id = archived.value, status = PlantStatus.Archived)
      execute(dataSource, "update plant set substrate = '[]' where id = ?", archived.value)

      assertEquals(plantStore.listActivePlants(), ListAttentionPlantsResult.Read(Vector(AttentionPlant(active, Instant.EPOCH))))

  test("should report an invalid registration timestamp"):
    Using.resource(openStoreResource): resource =>
      val source = resource.dataSource
      val plant  = PlantId(buildUuid(1).toString)
      seedPlant(source, id = plant.value)
      execute(source, "update plant set registered_at = 'today' where id = ?", plant.value)

      resource.plantStore.listActivePlants() match
        case ListAttentionPlantsResult.ReadFailed(reason) => assertEquals(reason.getMessage, "invalid stored timestamp: today")
        case other                                        => fail(s"expected ReadFailed, got $other")

  test("should report a missing operation table when reading waterings"):
    Using.resource(openStoreResource): resource =>
      execute(resource.dataSource, "drop table operation")

      resource.plantStore.readWaterings(PlantId(buildUuid(1).toString), unbounded, 20) match
        case ReadWateringsResult.ReadFailed(reason) => assert(reason.getMessage.contains("no such table: operation"))
        case other                                  => fail(s"expected ReadFailed, got $other")

  test("should report a missing plant table when listing active plants"):
    Using.resource(openStoreResource): resource =>
      execute(resource.dataSource, "drop table plant_photo")
      execute(resource.dataSource, "drop table plant")

      resource.plantStore.listActivePlants() match
        case ListAttentionPlantsResult.ReadFailed(reason) => assert(reason.getMessage.contains("no such table: plant"))
        case other                                        => fail(s"expected ReadFailed, got $other")

  final private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      plantStore: PlantStore & PlantAttentionReader,
      operationStore: OperationStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, SqlitePlantStore.make(connection.transactor), SqliteOperationStore.make(connection.transactor))

  private def seedOperations(store: OperationStore, operations: Vector[Operation]): Unit =
    operations.foreach: operation =>
      assertEquals(store.addOperation(operation, maybePlantSubstrate = None), AddOperationResult.Logged(operation.id))

  private def seedPlant(source: DataSource, id: String, status: PlantStatus = PlantStatus.Active): Unit =
    val substrate = s"""[{"component":"${perliteId.value}","share":100}]"""
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus lyrata', 'Balcony', ?, ?, ?)",
      id,
      status.productPrefix,
      substrate,
      sqliteInstant.format(Instant.EPOCH)
    )
