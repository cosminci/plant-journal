package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import gardening.domain.*
import gardening.usecases.substrates.SubstrateMixStore
import gardening.usecases.substrates.SubstrateMixStore.*
import io.github.iltotore.iron.autoRefine
import org.flywaydb.core.Flyway

import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteSubstrateMixStoreSeamIntegrationTest extends munit.FunSuite:

  private val mixId     = buildUuid(41)
  private val perliteId = SubstrateComponentId(buildUuid(3))
  private val substrate = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid test substrate"))
  private val mix       = SubstrateMix(mixId, SubstrateMixName("Cactus mix"), SubstrateMixNotes("Free-draining").some, substrate)

  test("should persist and permanently delete substrate mixes"):
    Using.resource(openStoreResource): resource =>
      val store = resource.store

      val listBeforeSaveResult  = store.list
      val saveResult            = store.save(mix)
      val listAfterSaveResult   = store.list
      val deleteResult          = store.delete(mixId)
      val listAfterDeleteResult = store.list

      assertEquals(listBeforeSaveResult, GetSubstrateMixesResult.Read(Vector.empty))
      assertEquals(saveResult, SaveSubstrateMixResult.Saved(mix))
      assertEquals(listAfterSaveResult, GetSubstrateMixesResult.Read(Vector(mix)))
      assertEquals(deleteResult, DeleteSubstrateMixResult.Deleted)
      assertEquals(listAfterDeleteResult, GetSubstrateMixesResult.Read(Vector.empty))

  test("should permanently delete a substrate mix that no longer exists"):
    Using.resource(openStoreResource): resource =>
      val result = resource.store.delete(UUID.randomUUID())

      assertEquals(result, DeleteSubstrateMixResult.Deleted)

  test("should report invalid stored substrate mix identifiers"):
    Using.resource(openStoreResource): resource =>
      val store      = resource.store
      val dataSource = resource.dataSource
      val _          = store.save(mix)
      execute(dataSource, s"update substrate_mix set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where id = '$mixId'")

      store.list match
        case GetSubstrateMixesResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid substrate mix id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt substrate mix id, got $other")

  test("should report invalid stored substrate mix substrate"):
    Using.resource(openStoreResource): resource =>
      val store      = resource.store
      val dataSource = resource.dataSource
      val _          = store.save(mix)
      execute(dataSource, s"update substrate_mix set substrate = '[]' where id = '$mixId'")

      store.list match
        case GetSubstrateMixesResult.ReadFailed(DatabaseCorruption(reason)) =>
          assert(reason.getMessage.startsWith("invalid stored substrate mix substrate: "))
        case other => fail(s"expected corrupt substrate mix content, got $other")

  test("should report substrate mix write and delete failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqliteSubstrateMixStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.save(mix)
      val deleteResult = readOnlyStore.delete(mixId)

      addResult match
        case SaveSubstrateMixResult.SaveFailed(_) => ()
        case other                                => fail(s"expected SaveFailed, got $other")
      deleteResult match
        case DeleteSubstrateMixResult.DeleteFailed(_) => ()
        case other                                    => fail(s"expected DeleteFailed, got $other")

  test("should report a substrate mix read failure when the substrate schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqliteSubstrateMixStore.make(connection.transactor)

      val result = store.list

      result match
        case GetSubstrateMixesResult.ReadFailed(_) => ()
        case other                                 => fail(s"expected ReadFailed, got $other")

  private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      store: SubstrateMixStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, buildStore(connection))

  private def buildStore(connection: SqliteConnection) =
    SqliteSubstrateMixStore.make(connection.transactor)
