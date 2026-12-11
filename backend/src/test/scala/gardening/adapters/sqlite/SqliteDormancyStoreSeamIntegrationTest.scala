package gardening.adapters.sqlite

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.domain.PlantId
import gardening.domain.plants.{DormancyPeriod, DormancyPeriodId}
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.{DateTimeException, Instant, LocalDate}
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqliteDormancyStoreSeamIntegrationTest extends FunSuite:

  test("should list only the requested plant's dormancy periods"):
    val plant      = PlantId(buildUuid(1).toString)
    val otherPlant = PlantId(buildUuid(2).toString)
    val start      = LocalDate.of(2026, 1, 1)
    val open       = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), startedAt = start, maybeEndedAt = None)
    val closed     = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.plusDays(1).some)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      seedPlant(source, otherPlant)
      val store = SqliteDormancyStore.make(database.transactor)
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)
      assertEquals(store.insertPeriod(otherPlant, closed), WriteDormancyResult.Written)

      val periods      = store.listPeriods(plant)
      val otherPeriods = store.listPeriods(otherPlant)

      assertEquals(periods, ListDormancyPeriodsResult.Read(Vector(open)))
      assertEquals(otherPeriods, ListDormancyPeriodsResult.Read(Vector(closed)))

  test("should persist a corrected dormancy period"):
    val plant  = PlantId(buildUuid(1).toString)
    val start  = LocalDate.of(2026, 1, 1)
    val open   = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), startedAt = start, maybeEndedAt = None)
    val closed = open.copy(maybeEndedAt = start.plusDays(1).some)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)

      val result  = store.updatePeriods(plant, NonEmptyList.one(closed))
      val periods = store.listPeriods(plant)

      assertEquals(result, WriteDormancyResult.Written)
      assertEquals(periods, ListDormancyPeriodsResult.Read(Vector(closed)))

  test("should roll back a correction batch when a period ID is missing"):
    val plant   = PlantId(buildUuid(1).toString)
    val start   = LocalDate.of(2026, 1, 1)
    val open    = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), startedAt = start, maybeEndedAt = None)
    val closed  = open.copy(maybeEndedAt = start.plusDays(1).some)
    val missing = closed.copy(id = DormancyPeriodId(buildUuid(2).toString))

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      assertEquals(store.insertPeriod(plant, open), WriteDormancyResult.Written)

      val result  = store.updatePeriods(plant, NonEmptyList.of(closed, missing))
      val periods = store.listPeriods(plant)

      result match
        case WriteDormancyResult.WriteFailed(reason) => assertEquals(reason.getMessage, s"missing dormancy period ${missing.id.value}")
        case other                                   => fail(s"expected WriteFailed, got $other")
      assertEquals(periods, ListDormancyPeriodsResult.Read(Vector(open)))

  test("should reject a duplicate dormancy period ID"):
    val plant  = PlantId(buildUuid(1).toString)
    val start  = LocalDate.of(2026, 1, 1)
    val period = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), startedAt = start, maybeEndedAt = None)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      assertEquals(store.insertPeriod(plant, period), WriteDormancyResult.Written)

      val duplicateInsertResult = store.insertPeriod(plant, period)

      duplicateInsertResult match
        case WriteDormancyResult.WriteFailed(reason) => assert(reason.getMessage.contains("UNIQUE constraint failed: dormancy_period.id"))
        case other                                   => fail(s"expected WriteFailed, got $other")

  test("should report a stored dormancy day outside the supported date range"):
    val plant         = PlantId(buildUuid(1).toString)
    val periodId      = DormancyPeriodId(buildUuid(1).toString)
    val outOfRangeDay = Long.MaxValue.toString

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      execute(source, "insert into dormancy_period values (?, ?, ?, null)", periodId.value, plant.value, outOfRangeDay)

      val periods = store.listPeriods(plant)

      periods match
        case ListDormancyPeriodsResult.ReadFailed(_: DateTimeException) => ()
        case other                                                      => fail(s"expected failed date conversion, got $other")

  test("should report a missing dormancy table when listing periods"):
    val plant = PlantId(buildUuid(1).toString)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      execute(source, "drop table dormancy_period")

      val periods = store.listPeriods(plant)

      periods match
        case ListDormancyPeriodsResult.ReadFailed(reason) => assert(reason.getMessage.contains("no such table: dormancy_period"))
        case other                                        => fail(s"expected ReadFailed, got $other")

  test("should report a missing dormancy table when correcting periods"):
    val plant  = PlantId(buildUuid(1).toString)
    val start  = LocalDate.of(2026, 1, 1)
    val closed = DormancyPeriod(DormancyPeriodId(buildUuid(1).toString), startedAt = start, maybeEndedAt = start.plusDays(1).some)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val store = SqliteDormancyStore.make(database.transactor)
      execute(source, "drop table dormancy_period")

      val result = store.updatePeriods(plant, NonEmptyList.one(closed))

      result match
        case WriteDormancyResult.WriteFailed(reason) => assert(reason.getMessage.contains("no such table: dormancy_period"))
        case other                                   => fail(s"expected WriteFailed, got $other")

  test("should preserve IDs and open periods when migrating timestamps to UTC dates"):
    val plant         = PlantId(buildUuid(1).toString)
    val openId        = DormancyPeriodId(buildUuid(1).toString)
    val closedId      = DormancyPeriodId(buildUuid(2).toString)
    val closedStart   = "2025-12-30T15:00:00Z"
    val lastUtcMoment = "2025-12-31T23:59:59.999999999Z"
    val utcDay        = LocalDate.of(2025, 12, 31)
    val closed        = DormancyPeriod(closedId, startedAt = utcDay.minusDays(1), maybeEndedAt = utcDay.some)
    val open          = DormancyPeriod(openId, startedAt = utcDay, maybeEndedAt = None)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      val _      = Flyway.configure().dataSource(source).target("3").load().migrate()
      seedPlant(source, plant)
      execute(source, "insert into dormancy_period values (?, ?, ?, ?)", closedId.value, plant.value, closedStart, lastUtcMoment)
      execute(source, "insert into dormancy_period values (?, ?, ?, null)", openId.value, plant.value, lastUtcMoment)

      migrate(source)
      val store   = SqliteDormancyStore.make(database.transactor)
      val periods = store.listPeriods(plant)

      assertEquals(periods, ListDormancyPeriodsResult.Read(Vector(closed, open)))

  private def openDatabase =
    Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))

  private def migrate(source: DataSource): Unit =
    val _ = Flyway.configure().dataSource(source).load().migrate()

  private def seedPlant(source: DataSource, id: PlantId): Unit =
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus', 'Balcony', 'Active', '[]', ?)",
      id.value,
      sqliteInstant.format(Instant.EPOCH)
    )
