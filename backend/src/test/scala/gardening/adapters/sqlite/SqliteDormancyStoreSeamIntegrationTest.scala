package gardening.adapters.sqlite

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.domain.PlantId
import gardening.domain.plants.{DormancyPeriod, DormancyPeriodId}
import gardening.ports.DormancyStore
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.{DateTimeException, Instant, LocalDate}
import java.util.UUID
import javax.sql.DataSource
import scala.concurrent.duration.*
import scala.util.Using

class SqliteDormancyStoreSeamIntegrationTest extends FunSuite:
  private val plant      = PlantId(buildUuid(1).toString)
  private val otherPlant = PlantId(buildUuid(2).toString)
  private val open       = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), LocalDate.of(2026, 1, 1), maybeEndedAt = None)
  private val closed     = open.copy(maybeEndedAt = open.startedAt.plusDays(1).some)

  test("should list only the requested plant's dormancy periods"):
    withStore: (_, store) =>
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)
      val historical = closed.copy(id = DormancyPeriodId(buildUuid(2).toString))
      assertEquals(store.insertPeriod(otherPlant, historical), WriteDormancyResult.Written)

      assertEquals(store.listPeriods(plant), ListDormancyPeriodsResult.Read(Vector(open)))
      assertEquals(store.listPeriods(otherPlant), ListDormancyPeriodsResult.Read(Vector(historical)))

  test("should reject a duplicate dormancy period ID"):
    withStore: (_, store) =>
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)

      store.insertPeriod(plant, open) match
        case WriteDormancyResult.WriteFailed(reason) => assert(reason.getMessage.contains("UNIQUE constraint failed: dormancy_period.id"))
        case other                                   => fail(s"expected WriteFailed, got $other")

  test("should roll back a correction batch when a period ID is missing"):
    withStore: (_, store) =>
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)
      val missing = closed.copy(id = DormancyPeriodId(buildUuid(2).toString))

      val result = store.updatePeriods(plant, NonEmptyList.of(closed, missing))

      result match
        case WriteDormancyResult.WriteFailed(reason) => assertEquals(reason.getMessage, s"missing dormancy period ${missing.id.value}")
        case other                                   => fail(s"expected WriteFailed, got $other")
      assertEquals(store.listPeriods(plant), ListDormancyPeriodsResult.Read(Vector(open)))

  test("should persist a corrected dormancy period"):
    withStore: (_, store) =>
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)

      val result = store.updatePeriods(plant, NonEmptyList.one(closed))

      assertEquals(result, WriteDormancyResult.Written)
      assertEquals(store.listPeriods(plant), ListDormancyPeriodsResult.Read(Vector(closed)))

  test("should report a stored dormancy day outside the supported date range"):
    withStore: (source, store) =>
      execute(source, "insert into dormancy_period values (?, ?, ?, null)", open.id.value, plant.value, Long.MaxValue.toString)

      store.listPeriods(plant) match
        case ListDormancyPeriodsResult.ReadFailed(_: DateTimeException) => ()
        case other                                                      => fail(s"expected failed date conversion, got $other")

  test("should report a missing dormancy table when listing periods"):
    withStore: (source, store) =>
      execute(source, "drop table dormancy_period")

      store.listPeriods(plant) match
        case ListDormancyPeriodsResult.ReadFailed(reason) => assert(reason.getMessage.contains("no such table: dormancy_period"))
        case other                                        => fail(s"expected ReadFailed, got $other")

  test("should report a missing dormancy table when correcting periods"):
    withStore: (source, store) =>
      execute(source, "drop table dormancy_period")

      store.updatePeriods(plant, NonEmptyList.one(closed)) match
        case WriteDormancyResult.WriteFailed(reason) => assert(reason.getMessage.contains("no such table: dormancy_period"))
        case other                                   => fail(s"expected WriteFailed, got $other")

  test("should preserve IDs and open periods when migrating timestamps to UTC dates"):
    Using.resource(connect()): connection =>
      val source   = connection.dataSource
      val _        = Flyway.configure().dataSource(source).target("3").load().migrate()
      val closedId = DormancyPeriodId(buildUuid(2).toString)
      seedPlant(source, plant)
      execute(
        source,
        "insert into dormancy_period values (?, ?, ?, ?)",
        closedId.value,
        plant.value,
        "2025-12-30T15:00:00Z",
        "2025-12-31T23:59:59.999999999Z"
      )
      execute(source, "insert into dormancy_period values (?, ?, ?, null)", open.id.value, plant.value, "2025-12-31T23:59:59.999999999Z")

      val _ = Flyway.configure().dataSource(source).load().migrate()

      val end      = LocalDate.of(2025, 12, 31)
      val expected = Vector(DormancyPeriod(closedId, end.minusDays(1), end.some), open.copy(startedAt = end))
      assertEquals(SqliteDormancyStore.make(connection.transactor).listPeriods(plant), ListDormancyPeriodsResult.Read(expected))

  private def withStore(test: (DataSource, DormancyStore) => Unit): Unit =
    Using.resource(connect()): connection =>
      val source = connection.dataSource
      val _      = Flyway.configure().dataSource(source).load().migrate()
      seedPlant(source, plant)
      seedPlant(source, otherPlant)
      test(source, SqliteDormancyStore.make(connection.transactor))

  private def connect(): SqliteConnection =
    Sqlite.make(5.seconds).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))

  private def seedPlant(source: DataSource, id: PlantId): Unit =
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus', 'Balcony', 'Active', '[]', ?)",
      id.value,
      sqliteInstant.format(Instant.EPOCH)
    )
