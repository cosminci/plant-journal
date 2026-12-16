package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.adapters.sqlite.SqliteHelpers.makeReadOnly
import gardening.domain.*
import gardening.ports.SubstrateStore
import gardening.ports.SubstrateStore.AddSubstrateComponentResult
import gardening.ports.SubstrateStore.DeleteSubstrateMixResult
import gardening.ports.SubstrateStore.GetSubstrateComponentResult
import gardening.ports.SubstrateStore.GetSubstrateComponentsResult
import gardening.ports.SubstrateStore.GetSubstrateMixesResult
import gardening.ports.SubstrateStore.SaveSubstrateMixResult
import gardening.ports.SubstrateStore.UpdateSubstrateComponentResult
import io.github.iltotore.iron.autoRefine
import org.flywaydb.core.Flyway

import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteSubstrateStoreSeamIntegrationTest extends munit.FunSuite:

  private val componentId   = SubstrateComponentId(buildUuid(31))
  private val perliteId     = SubstrateComponentId(buildUuid(3))
  private val componentData = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
  private val component     = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)

  private val mixId     = buildUuid(41)
  private val substrate = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid test substrate"))
  private val mix       = SubstrateMix(mixId, SubstrateMixName("Cactus mix"), SubstrateMixNotes("Free-draining").some, substrate)

  test("should persist additions, edits, and archiving"):
    Using.resource(openStoreResource): resource =>
      val store               = resource.store
      val readBeforeAddResult = store.getSubstrateComponent(componentId)
      val listBeforeAddResult = store.getSubstrateComponents

      val addResult              = store.addSubstrateComponent(component)
      val readAfterAddResult     = store.getSubstrateComponent(componentId)
      val editedData             = SubstrateComponentData(SubstrateComponentName("Fine pumice"), none)
      val editedComponent        = component.copy(data = editedData)
      val editResult             = store.updateSubstrateComponent(editedComponent)
      val archivedComponent      = editedComponent.copy(status = SubstrateComponentStatus.Archived)
      val archiveResult          = store.updateSubstrateComponent(archivedComponent)
      val readAfterArchiveResult = store.getSubstrateComponent(componentId)

      assertEquals(readBeforeAddResult, GetSubstrateComponentResult.RecordMissing)
      assertEquals(listBeforeAddResult, GetSubstrateComponentsResult.Read(Vector.empty))
      assertEquals(addResult, AddSubstrateComponentResult.Added(component))
      assertEquals(readAfterAddResult, GetSubstrateComponentResult.Read(component))
      assertEquals(editResult, UpdateSubstrateComponentResult.Updated)
      assertEquals(archiveResult, UpdateSubstrateComponentResult.Updated)
      assertEquals(readAfterArchiveResult, GetSubstrateComponentResult.Read(archivedComponent))

  test("should report an update failure for an unknown substrate component"):
    Using.resource(openStoreResource): resource =>
      val result = resource.store.updateSubstrateComponent(component)

      result match
        case UpdateSubstrateComponentResult.UpdateFailed(_) => ()
        case other                                          => fail(s"expected UpdateFailed, got $other")

  test("should report invalid stored component identifiers"):
    Using.resource(openStoreResource): resource =>
      val dataSource = resource.dataSource
      val _          = resource.store.addSubstrateComponent(component)
      execute(dataSource, "update substrate_component set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where name = 'Pumice'")

      resource.store.getSubstrateComponents match
        case GetSubstrateComponentsResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid substrate component id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt substrate components, got $other")

  test("should reject invalid stored substrate component status"):
    Using.resource(openStoreResource): resource =>
      val _                   = resource.store.addSubstrateComponent(component)
      val invalidStatusUpdate = "update substrate_component set status = 'Unknown' where name = 'Pumice'"
      val rejected            = intercept[java.sql.SQLException](execute(resource.dataSource, invalidStatusUpdate))

      assert(rejected.getMessage.contains("CHECK constraint failed"))

      Using.resource(resource.dataSource.getConnection()): connection =>
        Using.resource(connection.createStatement()): statement =>
          val _ = statement.execute("pragma ignore_check_constraints = on")
          val _ = statement.executeUpdate(invalidStatusUpdate)
      resource.store.getSubstrateComponent(componentId) match
        case GetSubstrateComponentResult.ReadFailed(_: DatabaseCorruption) => ()
        case other                                                         => fail(s"expected corrupt substrate component, got $other")

  test("should report write failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqliteSubstrateStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.addSubstrateComponent(component)
      val updateResult = readOnlyStore.updateSubstrateComponent(component)

      addResult match
        case AddSubstrateComponentResult.AddFailed(_) => ()
        case other                                    => fail(s"expected AddFailed, got $other")
      updateResult match
        case UpdateSubstrateComponentResult.UpdateFailed(_) => ()
        case other                                          => fail(s"expected UpdateFailed, got $other")

  test("should report read failures when the substrate schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqliteSubstrateStore.make(connection.transactor)

      val readResult = store.getSubstrateComponents
      val getResult  = store.getSubstrateComponent(componentId)

      readResult match
        case GetSubstrateComponentsResult.ReadFailed(_) => ()
        case other                                      => fail(s"expected ReadFailed, got $other")
      getResult match
        case GetSubstrateComponentResult.ReadFailed(_) => ()
        case other                                     => fail(s"expected ReadFailed, got $other")

  test("should persist and permanently delete substrate mixes"):
    Using.resource(openStoreResource): resource =>
      val store = resource.store

      val listBeforeSaveResult  = store.getSubstrateMixes
      val saveResult            = store.saveSubstrateMix(mix)
      val listAfterSaveResult   = store.getSubstrateMixes
      val deleteResult          = store.deleteSubstrateMix(mixId)
      val listAfterDeleteResult = store.getSubstrateMixes

      assertEquals(listBeforeSaveResult, GetSubstrateMixesResult.Read(Vector.empty))
      assertEquals(saveResult, SaveSubstrateMixResult.Saved(mix))
      assertEquals(listAfterSaveResult, GetSubstrateMixesResult.Read(Vector(mix)))
      assertEquals(deleteResult, DeleteSubstrateMixResult.Deleted)
      assertEquals(listAfterDeleteResult, GetSubstrateMixesResult.Read(Vector.empty))

  test("should permanently delete a substrate mix that no longer exists"):
    Using.resource(openStoreResource): resource =>
      val result = resource.store.deleteSubstrateMix(UUID.randomUUID())

      assertEquals(result, DeleteSubstrateMixResult.Deleted)

  test("should report invalid stored substrate mix identifiers"):
    Using.resource(openStoreResource): resource =>
      val store      = resource.store
      val dataSource = resource.dataSource
      val _          = store.saveSubstrateMix(mix)
      execute(dataSource, s"update substrate_mix set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where id = '$mixId'")

      store.getSubstrateMixes match
        case GetSubstrateMixesResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid substrate mix id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt substrate mix id, got $other")

  test("should report invalid stored substrate mix substrate"):
    Using.resource(openStoreResource): resource =>
      val store      = resource.store
      val dataSource = resource.dataSource
      val _          = store.saveSubstrateMix(mix)
      execute(dataSource, s"update substrate_mix set substrate = '[]' where id = '$mixId'")

      store.getSubstrateMixes match
        case GetSubstrateMixesResult.ReadFailed(DatabaseCorruption(reason)) =>
          assert(reason.getMessage.startsWith("invalid stored substrate mix substrate: "))
        case other => fail(s"expected corrupt substrate mix content, got $other")

  test("should report substrate mix write and delete failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqliteSubstrateStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.saveSubstrateMix(mix)
      val deleteResult = readOnlyStore.deleteSubstrateMix(mixId)

      addResult match
        case SaveSubstrateMixResult.SaveFailed(_) => ()
        case other                                => fail(s"expected SaveFailed, got $other")
      deleteResult match
        case DeleteSubstrateMixResult.DeleteFailed(_) => ()
        case other                                    => fail(s"expected DeleteFailed, got $other")

  test("should report a substrate mix read failure when the substrate schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqliteSubstrateStore.make(connection.transactor)

      val result = store.getSubstrateMixes

      result match
        case GetSubstrateMixesResult.ReadFailed(_) => ()
        case other                                 => fail(s"expected ReadFailed, got $other")

  private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      store: SubstrateStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, buildStore(connection))

  private def buildStore(connection: SqliteConnection) =
    SqliteSubstrateStore.make(connection.transactor)
