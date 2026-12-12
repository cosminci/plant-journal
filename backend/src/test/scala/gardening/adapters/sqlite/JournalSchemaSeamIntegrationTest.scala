package gardening.adapters.sqlite

import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import munit.FunSuite
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException

import java.sql.SQLException
import java.time.{Instant, LocalDate}
import javax.sql.DataSource
import scala.util.Using

class JournalSchemaSeamIntegrationTest extends FunSuite:

  test("should upgrade legacy rows without losing history or replacing existing registration dates"):
    val date  = Instant.parse("2026-01-01T00:00:00Z")
    val first = date.minusSeconds(60)
    val photo = buildUuid(21).toString
    val day   = LocalDate.of(2026, 1, 1)
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(buildUuid(1).toString))): database =>
      val source = database.dataSource
      val _      = Flyway.configure().dataSource(source).target("1").load().migrate()
      execute(source, "insert into plant values ('legacy', 'Ficus lyrata', 'Fig', 'Balcony', 'Active', '[]')")
      execute(
        source,
        "insert into operation values ('watering', 'legacy', ?, 'Care', ?)",
        sqliteInstant.format(date),
        """{"actions":["Watered","Fertilized"],"pesticides":[],"moisture":"Wet","note":"a little dry"}"""
      )
      execute(
        source,
        "insert into operation values ('pruning', 'legacy', ?, 'Care', ?)",
        sqliteInstant.format(first),
        """{"actions":["Pruned"],"pesticides":[],"moisture":"Wet"}"""
      )
      execute(source, "insert into plant_photo values (?, 'legacy', ?)", photo, sqliteInstant.format(date))
      val _ = Flyway.configure().dataSource(source).target("4").load().migrate()
      seedRegisteredPlant(source)
      execute(source, "insert into dormancy_period values ('winter', 'legacy', ?, null)", day.toEpochDay.toString)

      val _ = Flyway.configure().dataSource(source).load().migrate()

      val plants             = readRows(source, "select id, registered_at from plant order by id")
      val operations         = readRows(source, "select id, date, is_watering from operation order by date")
      val photos             = readRows(source, "select id, plant_id, captured_at from plant_photo")
      val periods            = readRows(source, "select id, plant_id, started_day, ended_day is null from dormancy_period")
      val expectedPlants     = Vector(Vector("legacy", sqliteInstant.format(first)), Vector("registered", sqliteInstant.format(Instant.EPOCH)))
      val expectedOperations = Vector(Vector("pruning", sqliteInstant.format(first), "0"), Vector("watering", sqliteInstant.format(date), "1"))
      val expectedPhotos     = Vector(Vector(photo, "legacy", sqliteInstant.format(date)))
      val expectedPeriods    = Vector(Vector("winter", "legacy", day.toEpochDay.toString, "1"))

      assertEquals(plants, expectedPlants)
      assertEquals(operations, expectedOperations)
      assertEquals(photos, expectedPhotos)
      assertEquals(periods, expectedPeriods)
      assertEquals(readRows(source, "pragma foreign_key_check"), Vector.empty)
      intercept[SQLException](execute(source, "update plant set registered_at = null"))
      intercept[SQLException](execute(source, "update operation set is_watering = null"))

  test("should leave a legacy plant untouched if no registration timestamp can be recovered"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(buildUuid(2).toString))): database =>
      val source = database.dataSource
      val _      = Flyway.configure().dataSource(source).target("4").load().migrate()
      execute(source, "insert into plant (id, species, location, status, substrate) values ('no-history', 'Ficus lyrata', 'Balcony', 'Active', '[]')")

      val error = intercept[FlywayException](Flyway.configure().dataSource(source).load().migrate())

      assert(error.getMessage.contains("NOT NULL constraint failed: plant_backfilled.registered_at"))
      assertEquals(readRows(source, "select id, registered_at is null from plant"), Vector(Vector("no-history", "1")))

  test("should not guess the watering flag when a legacy care payload has no actions array"):
    Using.resource(Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(buildUuid(3).toString))): database =>
      val source = database.dataSource
      val _      = Flyway.configure().dataSource(source).target("4").load().migrate()
      seedRegisteredPlant(source)
      execute(source, "insert into operation values ('unknown', 'registered', ?, 'Care', '{}', null)", sqliteInstant.format(Instant.EPOCH))

      val error = intercept[FlywayException](Flyway.configure().dataSource(source).load().migrate())

      assert(error.getMessage.contains("NOT NULL constraint failed: operation_backfilled.is_watering"))

  private def seedRegisteredPlant(source: DataSource): Unit =
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values ('registered', 'Ficus lyrata', 'Balcony', 'Active', '[]', ?)",
      sqliteInstant.format(Instant.EPOCH)
    )

  private def readRows(source: DataSource, query: String) =
    Using.Manager { use =>
      val statement = use(use(source.getConnection()).createStatement())
      val rows      = use(statement.executeQuery(query))
      val width     = rows.getMetaData.getColumnCount
      Iterator.continually(rows.next()).takeWhile(identity)
        .map(_ => Vector.tabulate(width)(index => Option(rows.getString(index + 1)).getOrElse(fail("unexpected SQL NULL")))).toVector
    }.fold(reason => fail("SQLite resource block failed", reason), identity)
