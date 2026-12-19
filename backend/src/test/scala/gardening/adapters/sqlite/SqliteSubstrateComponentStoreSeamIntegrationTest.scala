package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import gardening.domain.*
import gardening.usecases.substrates.SubstrateComponentStore
import gardening.usecases.substrates.SubstrateComponentStore.*
import org.flywaydb.core.Flyway

import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteSubstrateComponentStoreSeamIntegrationTest extends munit.FunSuite:

  private val componentId   = SubstrateComponentId(buildUuid(31))
  private val componentData = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
  private val component     = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)

  test("should persist additions, edits, and archiving"):
    Using.resource(openStoreResource): resource =>
      val store               = resource.store
      val readBeforeAddResult = store.read(componentId)
      val listBeforeAddResult = store.list

      val addResult              = store.add(component)
      val readAfterAddResult     = store.read(componentId)
      val editedData             = SubstrateComponentData(SubstrateComponentName("Fine pumice"), none)
      val editedComponent        = component.copy(data = editedData)
      val editResult             = store.update(editedComponent)
      val archivedComponent      = editedComponent.copy(status = SubstrateComponentStatus.Archived)
      val archiveResult          = store.update(archivedComponent)
      val readAfterArchiveResult = store.read(componentId)

      assertEquals(readBeforeAddResult, GetSubstrateComponentResult.RecordMissing)
      assertEquals(listBeforeAddResult, GetSubstrateComponentsResult.Read(Vector.empty))
      assertEquals(addResult, AddSubstrateComponentResult.Added(component))
      assertEquals(readAfterAddResult, GetSubstrateComponentResult.Read(component))
      assertEquals(editResult, UpdateSubstrateComponentResult.Updated)
      assertEquals(archiveResult, UpdateSubstrateComponentResult.Updated)
      assertEquals(readAfterArchiveResult, GetSubstrateComponentResult.Read(archivedComponent))

  test("should report an update failure for an unknown substrate component"):
    Using.resource(openStoreResource): resource =>
      val result = resource.store.update(component)

      result match
        case UpdateSubstrateComponentResult.UpdateFailed(_) => ()
        case other                                          => fail(s"expected UpdateFailed, got $other")

  test("should report invalid stored component identifiers"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val _          = resource.store.add(component)
      execute(dataSource, "update substrate_component set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where name = 'Pumice'")

      resource.store.list match
        case GetSubstrateComponentsResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid substrate component id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt substrate components, got $other")

  test("should reject invalid stored substrate component status"):
    Using.resource(openStoreResource): resource =>
      val _                   = resource.store.add(component)
      val invalidStatusUpdate = "update substrate_component set status = 'Unknown' where name = 'Pumice'"
      val rejected            = intercept[java.sql.SQLException](execute(resource.dataSource, invalidStatusUpdate))

      assert(rejected.getMessage.contains("CHECK constraint failed"))

      Using.resource(resource.dataSource.getConnection()): connection =>
        Using.resource(connection.createStatement()): statement =>
          val _ = statement.execute("pragma ignore_check_constraints = on")
          val _ = statement.executeUpdate(invalidStatusUpdate)
      resource.store.read(componentId) match
        case GetSubstrateComponentResult.ReadFailed(_: DatabaseCorruption) => ()
        case other                                                         => fail(s"expected corrupt substrate component, got $other")

  test("should report write failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqliteSubstrateComponentStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.add(component)
      val updateResult = readOnlyStore.update(component)

      addResult match
        case AddSubstrateComponentResult.AddFailed(_) => ()
        case other                                    => fail(s"expected AddFailed, got $other")
      updateResult match
        case UpdateSubstrateComponentResult.UpdateFailed(_) => ()
        case other                                          => fail(s"expected UpdateFailed, got $other")

  test("should report read failures when the substrate schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqliteSubstrateComponentStore.make(connection.transactor)

      val readResult = store.list
      val getResult  = store.read(componentId)

      readResult match
        case GetSubstrateComponentsResult.ReadFailed(_) => ()
        case other                                      => fail(s"expected ReadFailed, got $other")
      getResult match
        case GetSubstrateComponentResult.ReadFailed(_) => ()
        case other                                     => fail(s"expected ReadFailed, got $other")

  private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      store: SubstrateComponentStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, buildStore(connection))

  private def buildStore(connection: SqliteConnection) =
    SqliteSubstrateComponentStore.make(connection.transactor)
