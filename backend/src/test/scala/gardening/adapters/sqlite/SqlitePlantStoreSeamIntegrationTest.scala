package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{corruptionMessage, makeReadOnly}
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.usecases.operations.OperationStore
import gardening.usecases.operations.OperationStore.{AddOperationResult, GetOperationResult}
import gardening.usecases.plants.PlantStore
import gardening.usecases.plants.PlantStore.*
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.sql.Types
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqlitePlantStoreSeamIntegrationTest extends FunSuite:

  private val perliteId = SubstrateComponentId(buildUuid(3))

  private val date   = Instant.parse("2026-01-01T00:00:00Z")
  private val lecaId = SubstrateComponentId(buildUuid(7))

  private val perliteSubstrate    = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid perlite substrate"))
  private val lecaSubstrate       = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid LECA substrate"))
  private val defaultPlantDetails = PlantDetails(Species("Ficus lyrata"), none, Location("Balcony"), perliteSubstrate, PlantStatus.Active)
  private val care = OperationDetails.Care(Set(ActionType.Watered, ActionType.Fertilized), Set.empty, MoistureLevel.Wet, Note("a little dry").some)

  test("should persist a new active plant"):
    Using.resource(openStoreResource): resource =>
      val plantStore = resource.plantStore
      val newPlant   = Plant(PlantId("new"), defaultPlantDetails, Instant.EPOCH)

      val addResult  = plantStore.add(newPlant)
      val readResult = plantStore.read(newPlant.id)

      assertEquals(addResult, AddPlantResult.Added)
      assertEquals(readResult, ReadPlantResult.Found(newPlant))

  test("should return a plant with its persisted substrate"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val plantStore = resource.plantStore
      seedPlant(dataSource, id = "p1", maybeNickname = "Fig".some, substrate = List(perliteId -> 100))

      val expectedDetails = PlantDetails(Species("Ficus lyrata"), Nickname("Fig").some, Location("Balcony"), perliteSubstrate, PlantStatus.Active)

      val knownPlantResult   = plantStore.read(PlantId("p1"))
      val unknownPlantResult = plantStore.read(PlantId("missing"))

      assertEquals(knownPlantResult, ReadPlantResult.Found(Plant(PlantId("p1"), expectedDetails, Instant.EPOCH)))
      assertEquals(unknownPlantResult, ReadPlantResult.RecordMissing)

  test("should archive only an active plant's status and retain readable operation history"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")
      val plantId        = PlantId("p1")
      val operation      = Operation(OperationId("o1"), plantId, date, care)
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      val addResult      = operationStore.addOperation(operation, maybePlantSubstrate = None)

      val archivedPlant      = Plant(plantId, defaultPlantDetails.copy(status = PlantStatus.Archived), Instant.EPOCH)
      val archiveResult      = plantStore.archive(plantId)
      val rearchiveResult    = plantStore.archive(plantId)
      val unknownPlantResult = plantStore.archive(PlantId("unknown"))
      val readResult         = plantStore.read(plantId)
      val operationResult    = operationStore.getOperation(operation.id)

      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(archiveResult, ArchivePlantResult.Archived)
      assertEquals(rearchiveResult, ArchivePlantResult.PlantArchived)
      assertEquals(unknownPlantResult, ArchivePlantResult.PlantMissing)
      assertEquals(readResult, ReadPlantResult.Found(archivedPlant))
      assertEquals(operationResult, GetOperationResult.Read(operation))

  test("should report corrupt stored plant details as a read failure"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val plantStore = resource.plantStore
      seedPlant(dataSource, id = "duplicate-components", substrate = List(perliteId -> 60, perliteId -> 60))

      val readResult = plantStore.read(PlantId("duplicate-components"))

      readResult match
        case ReadPlantResult.ReadFailed(error) =>
          assertEquals(corruptionMessage(error), "invalid stored substrate: DecodingFailure at : DuplicateComponent".some)
        case other => fail(s"expected ReadFailed, got $other")

  test("should update every editable plant detail"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")
      val updatedSubstrate     = lecaSubstrate
      val maybeUpdatedNickname = Nickname("Monty").some
      val updatedDetails       =
        PlantDetails(Species("Monstera deliciosa"), maybeUpdatedNickname, Location("Living room"), updatedSubstrate, PlantStatus.Active)
      val updatedPlant = Plant(PlantId("p1"), updatedDetails, Instant.EPOCH)

      val plantStore   = resource.plantStore
      val updateResult = plantStore.update(updatedPlant)
      val readResult   = plantStore.read(updatedPlant.id)

      assertEquals(updateResult, UpdatePlantResult.Updated)
      assertEquals(readResult, ReadPlantResult.Found(updatedPlant))

  test("should preserve archived status when editing details and reject stale active updates"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1", status = PlantStatus.Archived)
      val activePlant   = Plant(PlantId("p1"), defaultPlantDetails, Instant.EPOCH)
      val archivedPlant = activePlant.copy(details = activePlant.details.copy(substrate = lecaSubstrate, status = PlantStatus.Archived))

      val plantStore        = resource.plantStore
      val staleUpdateResult = plantStore.update(activePlant)
      val updateResult      = plantStore.update(archivedPlant)
      val readResult        = plantStore.read(archivedPlant.id)

      assertEquals(staleUpdateResult, UpdatePlantResult.TransitionRejected)
      assertEquals(updateResult, UpdatePlantResult.Updated)
      assertEquals(readResult, ReadPlantResult.Found(archivedPlant))

  test("should report a missing plant when updating an unknown id"):
    Using.resource(openStoreResource): resource =>
      assertEquals(resource.plantStore.update(Plant(PlantId("missing"), defaultPlantDetails, Instant.EPOCH)), UpdatePlantResult.PlantMissing)

  test("should report write failures for plants when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")
      val readOnlyStore = SqlitePlantStore.make(Transactor(dataSource, connectionConfig = makeReadOnly))

      readOnlyStore.update(Plant(PlantId("p1"), defaultPlantDetails, Instant.EPOCH)) match
        case UpdatePlantResult.UpdateFailed(_) => ()
        case other                             => fail(s"expected UpdateFailed, got $other")
      readOnlyStore.archive(PlantId("p1")) match
        case ArchivePlantResult.ArchiveFailed(_) => ()
        case other                               => fail(s"expected ArchiveFailed, got $other")

  test("should report add and read failures for plants when the schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val plantStore = SqlitePlantStore.make(connection.transactor)
      plantStore.add(Plant(PlantId("new"), defaultPlantDetails, Instant.EPOCH)) match
        case AddPlantResult.AddFailed(_) => ()
        case other                       => fail(s"expected AddFailed, got $other")
      plantStore.read(PlantId("p1")) match
        case ReadPlantResult.ReadFailed(_) => ()
        case other                         => fail(s"expected ReadFailed, got $other")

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

  private def seedPlant(
      dataSource: DataSource,
      id: String,
      maybeNickname: Option[String] = None,
      status: PlantStatus = PlantStatus.Active,
      substrate: List[(SubstrateComponentId, Int)] = List(perliteId -> 100)
  ): Unit =
    val connection = dataSource.getConnection()
    try
      val statement = connection.prepareStatement(
        "insert into plant (id, species, nickname, location, status, substrate, registered_at) values (?, ?, ?, ?, ?, ?, ?)"
      )
      statement.setString(1, id)
      statement.setString(2, "Ficus lyrata")
      maybeNickname.fold(statement.setNull(3, Types.VARCHAR))(nickname => statement.setString(3, nickname))
      statement.setString(4, "Balcony")
      statement.setString(5, status.productPrefix)
      val substrateJson = substrate.map((component, share) => s"""{"component":"${component.value}","share":$share}""").mkString("[", ",", "]")
      statement.setString(6, substrateJson)
      statement.setString(7, sqliteInstant.format(Instant.EPOCH))
      val _ = statement.executeUpdate()
      statement.close()
    finally connection.close()
