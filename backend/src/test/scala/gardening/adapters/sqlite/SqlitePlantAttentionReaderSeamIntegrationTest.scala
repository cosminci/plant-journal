package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.ports.DormancyStore.ListDormancyPeriodsResult
import gardening.ports.OperationStore.AddOperationResult
import gardening.ports.PlantAttentionReader.{ListAttentionPlantsResult, ReadWateringsResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.operations.*
import gardening.domain.plants.{DormancyPeriod, DormancyPeriodId, PlantStatus}
import gardening.ports.{PlantStore, PlantAttentionReader, OperationStore}
import gardening.adapters.sqlite.SqliteHelpers.execute
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException

import java.sql.SQLException
import java.time.{Instant, LocalDate}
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

  test("should upgrade V1 journal rows without losing history or replacing existing registration dates"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val source = connection.dataSource
      val _      = Flyway.configure().dataSource(source).target("1").load().migrate()
      val plant  = PlantId("legacy")
      val first  = date.minusSeconds(60)
      val photo  = UUID.randomUUID().toString
      execute(
        source,
        "insert into plant values (?, 'Ficus lyrata', 'Fig', 'Balcony', 'Active', ?)",
        plant.value,
        s"""[{"component":"${perliteId.value}","share":100}]"""
      )
      execute(
        source,
        "insert into operation values ('watering', ?, ?, 'Care', ?)",
        plant.value,
        sqliteInstant.format(date),
        """{"actions":["Watered","Fertilized"],"pesticides":[],"moisture":"Wet","note":"a little dry"}"""
      )
      execute(
        source,
        "insert into operation values ('pruning', ?, ?, 'Care', ?)",
        plant.value,
        sqliteInstant.format(first),
        """{"actions":["Pruned"],"pesticides":[],"moisture":"Wet"}"""
      )
      execute(source, "insert into plant_photo values (?, ?, ?)", photo, plant.value, sqliteInstant.format(date))
      val _          = Flyway.configure().dataSource(source).target("4").load().migrate()
      val registered = PlantId("already-backfilled")
      seedPlant(source, id = registered.value)
      val day = LocalDate.of(2026, 1, 1)
      execute(source, "insert into dormancy_period values ('winter', ?, ?, null)", plant.value, day.toEpochDay.toString)

      val _ = Flyway.configure().dataSource(source).load().migrate()

      val store          = SqlitePlantStore.make(connection.transactor)
      val expectedPlants =
        ListAttentionPlantsResult.Read(Vector(AttentionPlant(plant, first), AttentionPlant(registered, Instant.EPOCH)))
      val expectedPeriods = ListDormancyPeriodsResult.Read(Vector(DormancyPeriod(DormancyPeriodId("winter"), day, maybeEndedAt = None)))
      assertEquals(store.listActivePlants(), expectedPlants)
      assertEquals(store.readWaterings(plant, unbounded, 20), ReadWateringsResult.Read(Vector(date)))
      assertEquals(SqliteDormancyStore.make(connection.transactor).listPeriods(plant), expectedPeriods)
      Using.Manager { use =>
        val statement  = use(use(source.getConnection()).createStatement())
        val operations = use(statement.executeQuery("select count(*) from operation"))
        assert(operations.next())
        assertEquals(operations.getInt(1), 2)
        val photos = use(statement.executeQuery("select id, plant_id from plant_photo"))
        assert(photos.next())
        assertEquals(photos.getString(1), photo)
        assertEquals(photos.getString(2), plant.value)
        assert(!photos.next())
        val violations = use(statement.executeQuery("pragma foreign_key_check"))
        assert(!violations.next())
      }.fold(reason => fail("SQLite resource block failed", reason), identity)
      intercept[SQLException](execute(source, "update plant set registered_at = null"))
      intercept[SQLException](execute(source, "update operation set is_watering = null"))

  test("should leave a legacy plant untouched if no registration timestamp can be recovered"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val source = connection.dataSource
      val _      = Flyway.configure().dataSource(source).target("4").load().migrate()
      execute(source, "insert into plant (id, species, location, status, substrate) values ('no-history', 'Ficus lyrata', 'Balcony', 'Active', '[]')")

      val error = intercept[FlywayException](Flyway.configure().dataSource(source).load().migrate())

      assert(error.getMessage.contains("NOT NULL constraint failed: plant_backfilled.registered_at"))
      Using.Manager { use =>
        val rows = use(use(use(source.getConnection()).createStatement()).executeQuery("select registered_at from plant where id = 'no-history'"))
        assert(rows.next())
        assertEquals(Option(rows.getString(1)), None)
      }.fold(reason => fail("SQLite resource block failed", reason), identity)

  test("should not guess the watering flag when a legacy care payload has no actions array"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val source = connection.dataSource
      val _      = Flyway.configure().dataSource(source).target("4").load().migrate()
      seedPlant(source, id = "p1")
      execute(source, "insert into operation values ('unknown', 'p1', ?, 'Care', '{}', null)", sqliteInstant.format(date))

      val error = intercept[FlywayException](Flyway.configure().dataSource(source).load().migrate())

      assert(error.getMessage.contains("NOT NULL constraint failed: operation_backfilled.is_watering"))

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
      status.toString,
      substrate,
      sqliteInstant.format(Instant.EPOCH)
    )
