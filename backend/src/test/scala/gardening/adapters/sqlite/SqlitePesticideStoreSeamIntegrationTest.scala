package gardening.adapters.sqlite

import cats.syntax.option.*
import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.{execute, makeReadOnly}
import gardening.domain.*
import gardening.ports.PesticideStore
import gardening.ports.PesticideStore.*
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
      val readBeforeAddResult = store.read(pesticideId)
      val listBeforeAddResult = store.list

      val addResult              = store.add(pesticide)
      val readAfterAddResult     = store.read(pesticideId)
      val editedData             = PesticideData(PesticideName("Wettable sulfur"), PesticideType.Treatment, PesticideInfo("2g/L").some)
      val editedPesticide        = pesticide.copy(data = editedData)
      val editResult             = store.update(editedPesticide)
      val archivedPesticide      = editedPesticide.copy(status = PesticideStatus.Archived)
      val archiveResult          = store.update(archivedPesticide)
      val readAfterArchiveResult = store.read(pesticideId)

      assertEquals(readBeforeAddResult, ReadPesticideResult.Missing)
      assertEquals(listBeforeAddResult, ListPesticidesResult.Listed(Vector.empty))
      assertEquals(addResult, AddPesticideResult.Added(pesticide))
      assertEquals(readAfterAddResult, ReadPesticideResult.Found(pesticide))
      assertEquals(editResult, UpdatePesticideResult.Updated)
      assertEquals(archiveResult, UpdatePesticideResult.Updated)
      assertEquals(readAfterArchiveResult, ReadPesticideResult.Found(archivedPesticide))

  test("should report an update failure for an unknown pesticide"):
    Using.resource(openStoreResource): resource =>
      val updateResult = resource.store.update(pesticide)

      updateResult match
        case UpdatePesticideResult.Failure(_) => ()
        case other                            => fail(s"expected Failure, got $other")

  test("should reject invalid stored pesticide values"):
    Using.resource(openStoreResource): resource =>
      val _ = resource.store.add(pesticide)
      execute(resource.dataSource, "update pesticide set id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx' where name = 'Sulfur'")

      resource.store.list match
        case ListPesticidesResult.Failure(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid pesticide id: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx")
        case other => fail(s"expected corrupt pesticide list, got $other")

    Using.resource(openStoreResource): resource =>
      val _ = resource.store.add(pesticide)
      Using.resource(resource.dataSource.getConnection()): connection =>
        Using.resource(connection.createStatement()): statement =>
          val _ = statement.execute("pragma ignore_check_constraints = on")
          val _ = statement.executeUpdate("update pesticide set type = 'Unknown' where name = 'Sulfur'")
      resource.store.read(pesticideId) match
        case ReadPesticideResult.Failure(_: DatabaseCorruption) => ()
        case other                                              => fail(s"expected corrupt pesticide, got $other")

    Using.resource(openStoreResource): resource =>
      val _ = resource.store.add(pesticide)
      Using.resource(resource.dataSource.getConnection()): connection =>
        Using.resource(connection.createStatement()): statement =>
          val _ = statement.execute("pragma ignore_check_constraints = on")
          val _ = statement.executeUpdate("update pesticide set status = 'Unknown' where name = 'Sulfur'")
      resource.store.read(pesticideId) match
        case ReadPesticideResult.Failure(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, "invalid pesticide status: Unknown")
        case other => fail(s"expected corrupt pesticide status, got $other")

    Using.resource(openStoreResource): resource =>
      val _                 = resource.store.add(pesticide)
      val invalidTypeUpdate = "update pesticide set type = 'Unknown' where name = 'Sulfur'"
      val rejected          = intercept[java.sql.SQLException](execute(resource.dataSource, invalidTypeUpdate))

      assert(rejected.getMessage.contains("CHECK constraint failed"))

  test("should report read and write failures when the database is read-only"):
    Using.resource(openStoreResource): resource =>
      val readOnlyStore = SqlitePesticideStore.make(Transactor(resource.dataSource, connectionConfig = makeReadOnly))

      val addResult    = readOnlyStore.add(pesticide)
      val updateResult = readOnlyStore.update(pesticide)

      addResult match
        case AddPesticideResult.Failure(_) => ()
        case other                         => fail(s"expected Failure, got $other")
      updateResult match
        case UpdatePesticideResult.Failure(_) => ()
        case other                            => fail(s"expected Failure, got $other")

  test("should report read failures when the pesticide schema is unavailable"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))): connection =>
      val store = SqlitePesticideStore.make(connection.transactor)

      val listResult      = store.list
      val pesticideResult = store.read(pesticideId)

      listResult match
        case ListPesticidesResult.Failure(_) => ()
        case other                           => fail(s"expected Failure, got $other")
      pesticideResult match
        case ReadPesticideResult.Failure(_) => ()
        case other                          => fail(s"expected Failure, got $other")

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
