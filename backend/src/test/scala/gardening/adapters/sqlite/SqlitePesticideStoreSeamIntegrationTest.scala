package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.ports.PesticideStore.{GetPesticidesResult, AddPesticideResult, GetPesticideResult, UpdatePesticideResult}
import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.domain.*
import gardening.ports.PesticideStore
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import org.flywaydb.core.Flyway

import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqlitePesticideStoreSeamIntegrationTest extends munit.FunSuite:

  private val pesticideId   = PesticideId(buildUuid(32))
  private val pesticideData = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("apply weekly").some)
  private val pesticide     = Pesticide(pesticideId, pesticideData, PesticideStatus.Active)

  test("should persist additions, edits, and archiving"):
    Using.resource(openStoreResource): resource =>
      val store               = resource.store
      val readBeforeAddResult = store.getPesticide(pesticideId)
      val listBeforeAddResult = store.getPesticides

      val addResult              = store.addPesticide(pesticide)
      val readAfterAddResult     = store.getPesticide(pesticideId)
      val editedData             = PesticideData(PesticideName("Wettable sulfur"), PesticideType.Treatment, PesticideInfo("2g/L").some)
      val editedPesticide        = pesticide.copy(data = editedData)
      val editResult             = store.updatePesticide(editedPesticide)
      val archivedPesticide      = editedPesticide.copy(status = PesticideStatus.Archived)
      val archiveResult          = store.updatePesticide(archivedPesticide)
      val readAfterArchiveResult = store.getPesticide(pesticideId)

      assertEquals(readBeforeAddResult, GetPesticideResult.RecordMissing)
      assertEquals(listBeforeAddResult, GetPesticidesResult.Read(Vector.empty))
      assertEquals(addResult, AddPesticideResult.Added(pesticide))
      assertEquals(readAfterAddResult, GetPesticideResult.Read(pesticide))
      assertEquals(editResult, UpdatePesticideResult.Updated)
      assertEquals(archiveResult, UpdatePesticideResult.Updated)
      assertEquals(readAfterArchiveResult, GetPesticideResult.Read(archivedPesticide))

  test("should report an update failure for an unknown pesticide"):
    Using.resource(openStoreResource): resource =>
      val result = resource.store.updatePesticide(pesticide)

      result match
        case UpdatePesticideResult.UpdateFailed(_) => ()
        case other                                 => fail(s"expected UpdateFailed, got $other")

  test("should reject invalid stored pesticide values"):
    Using.resource(openStoreResource): resource =>
      val _ = resource.store.addPesticide(pesticide)
      execute(resource.dataSource, "update pesticide set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where name = 'Sulfur'")

      resource.store.getPesticides match
        case GetPesticidesResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid pesticide id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt pesticide list, got $other")

    Using.resource(openStoreResource): resource =>
      val _ = resource.store.addPesticide(pesticide)
      Using.resource(resource.dataSource.getConnection()): connection =>
        Using.resource(connection.createStatement()): statement =>
          val _ = statement.execute("pragma ignore_check_constraints = on")
          val _ = statement.executeUpdate("update pesticide set type = 'Unknown' where name = 'Sulfur'")
      resource.store.getPesticide(pesticideId) match
        case GetPesticideResult.ReadFailed(_: DatabaseCorruption) => ()
        case other                                                => fail(s"expected corrupt pesticide, got $other")

    Using.resource(openStoreResource): resource =>
      val _                 = resource.store.addPesticide(pesticide)
      val invalidTypeUpdate = "update pesticide set type = 'Unknown' where name = 'Sulfur'"
      val rejected          = intercept[java.sql.SQLException](execute(resource.dataSource, invalidTypeUpdate))

      assert(rejected.getMessage.contains("CHECK constraint failed"))

  test("should report read and write failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqlitePesticideStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.addPesticide(pesticide)
      val updateResult = readOnlyStore.updatePesticide(pesticide)

      addResult match
        case AddPesticideResult.AddFailed(_) => ()
        case other                           => fail(s"expected AddFailed, got $other")
      updateResult match
        case UpdatePesticideResult.UpdateFailed(_) => ()
        case other                                 => fail(s"expected UpdateFailed, got $other")

  test("should report read failures when the pesticide schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqlitePesticideStore.make(connection.transactor)

      val readResult = store.getPesticides
      val getResult  = store.getPesticide(pesticideId)

      readResult match
        case GetPesticidesResult.ReadFailed(_) => ()
        case other                             => fail(s"expected ReadFailed, got $other")
      getResult match
        case GetPesticideResult.ReadFailed(_) => ()
        case other                            => fail(s"expected ReadFailed, got $other")

  private case class StoreResource(
      connection: SqliteConnection,
      dataSource: DataSource,
      store: PesticideStore
  ) extends AutoCloseable:
    override def close(): Unit = connection.close()

  private def openStoreResource =
    val connection = Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))
    val _          = Flyway.configure().dataSource(connection.dataSource).load().migrate()
    StoreResource(connection, connection.dataSource, buildStore(connection))

  private def buildStore(connection: SqliteConnection) =
    SqlitePesticideStore.make(connection.transactor)
