package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.ports.OperationStore.{GetOperationsResult, AddOperationResult}
import gardening.ports.PlantAttentionReader.ListAttentionPlantsResult
import gardening.ports.PlantStore.{ReadPlantResult, ListPlantsResult, AddPlantResult, CountArchivedPlantsResult, UpdatePlantResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.ports.{PlantStore, PlantAttentionReader, OperationStore}
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import com.augustnagro.magnum.Transactor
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

  private val date       = Instant.parse("2026-01-01T00:00:00Z")
  private val lecaId     = SubstrateComponentId(buildUuid(7))
  private val fullWindow = OperationWindow(offset = 0, size = 10)

  private val perliteSubstrate    = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid perlite substrate"))
  private val lecaSubstrate       = Substrate.of(List(SubstratePart(lecaId, share = 100))).getOrElse(fail("invalid LECA substrate"))
  private val defaultPlantDetails = PlantDetails(Species("Ficus lyrata"), none, Location("Balcony"), perliteSubstrate, PlantStatus.Active)
  private val care = OperationDetails.Care(Set(ActionType.Watered, ActionType.Fertilized), Set.empty, MoistureLevel.Wet, Note("a little dry").some)

  test("should persist a new active plant without operations"):
    Using.resource(openStoreResource): resource =>
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      val newPlant       = Plant(PlantId("new"), defaultPlantDetails, Instant.EPOCH)

      val addResult        = plantStore.add(newPlant)
      val plantsResult     = plantStore.list(PlantStatus.Active)
      val operationsResult = operationStore.getOperations(newPlant.id, fullWindow)

      assertEquals(addResult, AddPlantResult.Added)
      assertEquals(plantsResult, ListPlantsResult.Listed(Vector(newPlant)))
      assertEquals(operationsResult, GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)))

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

  test("should list plants by status without decoding records in the other view"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val plantStore = resource.plantStore
      seedPlant(dataSource, id = "active")
      seedPlant(dataSource, id = "archived", status = PlantStatus.Archived)

      val activePlant   = Plant(PlantId("active"), defaultPlantDetails, Instant.EPOCH)
      val archivedPlant = Plant(PlantId("archived"), defaultPlantDetails.copy(status = PlantStatus.Archived), Instant.EPOCH)

      val activePlantsBeforeResult   = plantStore.list(PlantStatus.Active)
      val archivedPlantsBeforeResult = plantStore.list(PlantStatus.Archived)
      execute(dataSource, "update plant set substrate = '[]' where id = ?", "archived")

      val activePlantsAfterResult   = plantStore.list(PlantStatus.Active)
      val archivedPlantsAfterResult = plantStore.list(PlantStatus.Archived)

      assertEquals(activePlantsBeforeResult, ListPlantsResult.Listed(Vector(activePlant)))
      assertEquals(archivedPlantsBeforeResult, ListPlantsResult.Listed(Vector(archivedPlant)))
      assertEquals(activePlantsAfterResult, ListPlantsResult.Listed(Vector(activePlant)))
      archivedPlantsAfterResult match
        case ListPlantsResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid stored substrate: DecodingFailure at : Empty")
        case other => fail(s"expected ReadFailed, got $other")

  test("should count zero archived plants in an empty store"):
    Using.resource(openStoreResource): resource =>
      val plantStore          = resource.plantStore
      val countArchivedResult = plantStore.countArchived

      assertEquals(countArchivedResult, CountArchivedPlantsResult.Counted(0L))

  test("should count archived plants without decoding their details"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "active")
      seedPlant(dataSource, id = "archived", status = PlantStatus.Archived)
      execute(dataSource, "update plant set substrate = '[]' where id = ?", "archived")

      val plantStore          = resource.plantStore
      val countArchivedResult = plantStore.countArchived
      val activePlantsResult  = plantStore.list(PlantStatus.Active)

      assertEquals(countArchivedResult, CountArchivedPlantsResult.Counted(1L))
      assertEquals(activePlantsResult, ListPlantsResult.Listed(Vector(Plant(PlantId("active"), defaultPlantDetails, Instant.EPOCH))))

  test("should persist an active plant's archived status and retain readable operation history"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")
      val plantId        = PlantId("p1")
      val operation      = Operation(OperationId("o1"), plantId, date, care)
      val plantStore     = resource.plantStore
      val operationStore = resource.operationStore
      val addResult      = operationStore.addOperation(operation, maybePlantSubstrate = None)

      val archivedPlant       = Plant(plantId, defaultPlantDetails.copy(status = PlantStatus.Archived), Instant.EPOCH)
      val archiveResult       = plantStore.update(archivedPlant)
      val unknownPlantResult  = plantStore.update(archivedPlant.copy(id = PlantId("unknown")))
      val staleUpdateResult   = plantStore.update(Plant(plantId, defaultPlantDetails, Instant.EPOCH))
      val countArchivedResult = plantStore.countArchived
      val operationsResult    = operationStore.getOperations(plantId, fullWindow)
      val activePlantsResult  = plantStore.list(PlantStatus.Active)

      val expectedOperationsResult = GetOperationsResult.Read(OperationPage(Vector(operation), hasNextPage = false))
      assertEquals(addResult, AddOperationResult.Logged(operation.id))
      assertEquals(archiveResult, UpdatePlantResult.Updated)
      assertEquals(unknownPlantResult, UpdatePlantResult.PlantMissing)
      assertEquals(staleUpdateResult, UpdatePlantResult.TransitionRejected)
      assertEquals(countArchivedResult, CountArchivedPlantsResult.Counted(1L))
      assertEquals(operationsResult, expectedOperationsResult)
      assertEquals(activePlantsResult, ListPlantsResult.Listed(Vector.empty))
      assertEquals(plantStore.read(plantId), ReadPlantResult.Found(archivedPlant))

  test("should report corrupt stored plant details as a read failure"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val plantStore = resource.plantStore
      seedPlant(dataSource, id = "duplicate-components", substrate = List(perliteId -> 60, perliteId -> 60))

      val readResult = plantStore.read(PlantId("duplicate-components"))

      readResult match
        case ReadPlantResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid stored substrate: DecodingFailure at : DuplicateComponent")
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

      val plantStore         = resource.plantStore
      val updateResult       = plantStore.update(updatedPlant)
      val readResult         = plantStore.read(updatedPlant.id)
      val activePlantsResult = plantStore.list(PlantStatus.Active)

      assertEquals(updateResult, UpdatePlantResult.Updated)
      assertEquals(readResult, ReadPlantResult.Found(updatedPlant))
      assertEquals(activePlantsResult, ListPlantsResult.Listed(Vector(updatedPlant)))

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

  test("should report a write failure for plants when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      seedPlant(dataSource, id = "p1")
      val readOnlyStore = SqlitePlantStore.make(Transactor(dataSource, connectionConfig = makeReadOnly))

      readOnlyStore.update(Plant(PlantId("p1"), defaultPlantDetails, Instant.EPOCH)) match
        case UpdatePlantResult.UpdateFailed(_) => ()
        case other                             => fail(s"expected UpdateFailed, got $other")

  test("should return read failures for plants, attention samples, and archived count when the schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val plantStore = SqlitePlantStore.make(connection.transactor)
      plantStore.add(Plant(PlantId("new"), defaultPlantDetails, Instant.EPOCH)) match
        case AddPlantResult.AddFailed(_) => ()
        case other                       => fail(s"expected AddFailed, got $other")
      plantStore.read(PlantId("p1")) match
        case ReadPlantResult.ReadFailed(_) => ()
        case other                         => fail(s"expected ReadFailed, got $other")
      plantStore.list(PlantStatus.Active) match
        case ListPlantsResult.ReadFailed(_) => ()
        case other                          => fail(s"expected ReadFailed, got $other")
      plantStore.listActivePlants() match
        case ListAttentionPlantsResult.ReadFailed(_) => ()
        case other                                   => fail(s"expected ReadFailed, got $other")
      plantStore.countArchived match
        case CountArchivedPlantsResult.ReadFailed(_) => ()
        case other                                   => fail(s"expected ReadFailed, got $other")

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
      statement.setString(5, status.toString)
      val substrateJson = substrate.map((component, share) => s"""{"component":"${component.value}","share":$share}""").mkString("[", ",", "]")
      statement.setString(6, substrateJson)
      statement.setString(7, sqliteInstant.format(Instant.EPOCH))
      val _ = statement.executeUpdate()
      statement.close()
    finally connection.close()
