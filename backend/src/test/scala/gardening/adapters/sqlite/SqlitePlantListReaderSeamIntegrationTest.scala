package gardening.adapters.sqlite

import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{corruptionMessage, execute}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.usecases.plants.PlantListReader
import gardening.usecases.plants.PlantListReader.*
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqlitePlantListReaderSeamIntegrationTest extends FunSuite:

  test("should list plants by status without decoding records in the other view"):
    Using.resource(openStoreResource): resource =>
      val dataSource    = resource.dataSource
      val roster        = resource.roster
      val substrate     = Substrate.of(List(SubstratePart(SubstrateComponentId(buildUuid(3)), share = 100))).getOrElse(fail("invalid substrate"))
      val details       = PlantDetails(Species("Ficus lyrata"), none, Location("Balcony"), substrate, PlantStatus.Active)
      val activePlant   = Plant(PlantId("active"), details, Instant.EPOCH)
      val archivedPlant = Plant(PlantId("archived"), details.copy(status = PlantStatus.Archived), Instant.EPOCH)
      seedPlant(dataSource, activePlant)
      seedPlant(dataSource, archivedPlant)

      val activePlantsBeforeResult   = roster.list(PlantStatus.Active)
      val archivedPlantsBeforeResult = roster.list(PlantStatus.Archived)
      execute(dataSource, "update plant set substrate = '[]' where id = ?", "archived")
      val activePlantsAfterResult   = roster.list(PlantStatus.Active)
      val archivedPlantsAfterResult = roster.list(PlantStatus.Archived)

      assertEquals(activePlantsBeforeResult, ListPlantsResult.Listed(Vector(activePlant)))
      assertEquals(archivedPlantsBeforeResult, ListPlantsResult.Listed(Vector(archivedPlant)))
      assertEquals(activePlantsAfterResult, ListPlantsResult.Listed(Vector(activePlant)))
      archivedPlantsAfterResult match
        case ListPlantsResult.ReadFailed(error) =>
          assertEquals(corruptionMessage(error), "invalid stored substrate: DecodingFailure at : Empty".some)
        case other => fail(s"expected ReadFailed, got $other")

  test("should count zero archived plants in an empty store"):
    Using.resource(openStoreResource): resource =>
      val countArchivedResult = resource.roster.countArchived

      assertEquals(countArchivedResult, CountArchivedPlantsResult.Counted(0L))

  private val ficus =
    val substrate = Substrate.of(List(SubstratePart(SubstrateComponentId(buildUuid(3)), share = 100))).getOrElse(fail("invalid substrate"))
    Plant(PlantId("active"), PlantDetails(Species("Ficus lyrata"), none, Location("Balcony"), substrate, PlantStatus.Active), Instant.EPOCH)

  test("should count archived plants without decoding their details"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, ficus)
      seedPlant(dataSource, ficus.copy(id = PlantId("archived"), details = ficus.details.copy(status = PlantStatus.Archived)))
      execute(dataSource, "update plant set substrate = '[]' where id = ?", "archived")

      val countArchivedResult = resource.roster.countArchived

      assertEquals(countArchivedResult, CountArchivedPlantsResult.Counted(1L))

  test("should report read failures when the schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val roster = SqlitePlantStore.make(connection.transactor)

      val listResult  = roster.list(PlantStatus.Active)
      val countResult = roster.countArchived

      listResult match
        case ListPlantsResult.ReadFailed(_) => ()
        case other                          => fail(s"expected ReadFailed, got $other")
      countResult match
        case CountArchivedPlantsResult.ReadFailed(_) => ()
        case other                                   => fail(s"expected ReadFailed, got $other")

  final private case class StoreResource(connection: SqliteConnection, dataSource: DataSource, roster: PlantListReader) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, SqlitePlantStore.make(connection.transactor))

  private def seedPlant(dataSource: DataSource, plant: Plant): Unit =
    val substrateJson = plant.details.substrate.parts.map(part => s"""{"component":"${part.componentId.value}","share":${part.share}}""")
    execute(
      dataSource,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, ?, ?, ?, ?, ?)",
      plant.id.value,
      plant.details.species.value,
      plant.details.location.value,
      plant.details.status.productPrefix,
      substrateJson.mkString("[", ",", "]"),
      sqliteInstant.format(plant.registeredAt)
    )
