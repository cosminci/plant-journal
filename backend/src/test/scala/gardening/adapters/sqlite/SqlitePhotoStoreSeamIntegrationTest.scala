package gardening.adapters.sqlite

import com.augustnagro.magnum.Transactor
import gardening.TestIds.buildUuid
import gardening.adapters.sqlite.SqliteHelpers.execute
import gardening.adapters.sqlite.SqliteHelpers.makeReadOnly
import gardening.domain.PlantId
import gardening.domain.plants.*
import gardening.ports.PhotoStore.DeletePhotoResult
import gardening.ports.PhotoStore.InsertPhotoResult
import gardening.ports.PhotoStore.ListPhotosResult
import io.github.iltotore.iron.autoRefine
import munit.FunSuite
import org.flywaydb.core.Flyway

import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

class SqlitePhotoStoreSeamIntegrationTest extends FunSuite:

  test("should add a photo for a plant and retrieve it"):
    val plant  = PlantId(buildUuid(1).toString)
    val photo  = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = Instant.parse("2026-01-01T00:00:00Z"))
    val window = PhotoWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val photos = SqlitePhotoStore.make(database.transactor)

      val addResult = photos.add(photo)
      val page      = photos.list(plant, window)

      assertEquals(addResult, InsertPhotoResult.Added(photo))
      assertEquals(page, ListPhotosResult.Read(PhotoPage(Vector(photo), hasNextPage = false)))

  test("should page photos by capture time descending and break ties by descending ID"):
    val plant               = PlantId(buildUuid(1).toString)
    val capturedAt          = Instant.parse("2026-01-01T00:00:00Z")
    val tiedTime            = capturedAt.plusMillis(100)
    val earliest            = PlantPhoto(PhotoId(buildUuid(24)), plant, capturedAt)
    val lowerTiedId         = PlantPhoto(PhotoId(buildUuid(22)), plant, tiedTime)
    val higherTiedId        = PlantPhoto(PhotoId(buildUuid(23)), plant, tiedTime)
    val latest              = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = capturedAt.plusMillis(200))
    val photosInInsertOrder = Vector(lowerTiedId, latest, earliest, higherTiedId)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val photos = SqlitePhotoStore.make(database.transactor)
      photosInInsertOrder.foreach: photo =>
        assertEquals(photos.add(photo), InsertPhotoResult.Added(photo))

      val firstPage  = photos.list(plant, PhotoWindow(offset = 0, size = 3))
      val secondPage = photos.list(plant, PhotoWindow(offset = 3, size = 3))

      val expectedFirst  = PhotoPage(Vector(latest, higherTiedId, lowerTiedId), hasNextPage = true)
      val expectedSecond = PhotoPage(Vector(earliest), hasNextPage = false)
      assertEquals(firstPage, ListPhotosResult.Read(expectedFirst))
      assertEquals(secondPage, ListPhotosResult.Read(expectedSecond))

  test("should remove a photo and return the removed record"):
    val plant  = PlantId(buildUuid(1).toString)
    val photo  = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = Instant.parse("2026-01-01T00:00:00Z"))
    val window = PhotoWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      seedPlant(database.dataSource, plant)
      val photos = SqlitePhotoStore.make(database.transactor)
      assertEquals(photos.add(photo), InsertPhotoResult.Added(photo))

      val removeResult = photos.remove(photo.id)
      val page         = photos.list(plant, window)

      assertEquals(removeResult, DeletePhotoResult.Removed(photo))
      assertEquals(page, ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))

  test("should return PlantMissing when adding a photo for an unknown plant"):
    val plant = PlantId(buildUuid(1).toString)
    val photo = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = Instant.parse("2026-01-01T00:00:00Z"))

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val photos = SqlitePhotoStore.make(database.transactor)

      val addResult = photos.add(photo)

      assertEquals(addResult, InsertPhotoResult.PlantMissing)

  test("should return PhotoMissing when removing an unknown photo"):
    val photoId = PhotoId(buildUuid(21))

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val photos = SqlitePhotoStore.make(database.transactor)

      val removeResult = photos.remove(photoId)

      assertEquals(removeResult, DeletePhotoResult.PhotoMissing)

  test("should return an empty photo list for an unknown plant"):
    val plant  = PlantId(buildUuid(1).toString)
    val window = PhotoWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      migrate(database.dataSource)
      val photos = SqlitePhotoStore.make(database.transactor)

      val page = photos.list(plant, window)

      assertEquals(page, ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))

  test("should report a corrupt capture time when listing or removing a photo"):
    val plant           = PlantId(buildUuid(1).toString)
    val photo           = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = Instant.parse("2026-01-01T00:00:00Z"))
    val window          = PhotoWindow(offset = 0, size = 10)
    val invalidTime     = "not-an-instant"
    val expectedMessage = s"invalid stored photo capturedAt: $invalidTime"

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val photos = SqlitePhotoStore.make(database.transactor)
      assertEquals(photos.add(photo), InsertPhotoResult.Added(photo))
      execute(source, "update plant_photo set captured_at = ? where id = ?", invalidTime, photo.id.value.toString)

      val page         = photos.list(plant, window)
      val removeResult = photos.remove(photo.id)

      page match
        case ListPhotosResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, expectedMessage)
        case other => fail(s"expected ReadFailed(DatabaseCorruption), got $other")
      removeResult match
        case DeletePhotoResult.RemoveFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, expectedMessage)
        case other => fail(s"expected RemoveFailed(DatabaseCorruption), got $other")

  test("should report a corrupt stored photo ID as a read failure"):
    val plant      = PlantId(buildUuid(1).toString)
    val capturedAt = "2026-01-01T00:00:00Z"
    val invalidId  = "z" * 36
    val window     = PhotoWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val photos = SqlitePhotoStore.make(database.transactor)
      execute(source, "insert into plant_photo (id, plant_id, captured_at) values (?, ?, ?)", invalidId, plant.value, capturedAt)

      val page = photos.list(plant, window)

      page match
        case ListPhotosResult.ReadFailed(DatabaseCorruption(reason)) =>
          assertEquals(reason.getMessage, s"invalid stored photo id: $invalidId")
        case other => fail(s"expected ReadFailed(DatabaseCorruption), got $other")

  test("should reject adding and removing photos when the database is read-only"):
    val plant    = PlantId(buildUuid(1).toString)
    val existing = PlantPhoto(PhotoId(buildUuid(21)), plant, capturedAt = Instant.parse("2026-01-01T00:00:00Z"))
    val newPhoto = existing.copy(id = PhotoId(buildUuid(22)))

    Using.resource(openDatabase): database =>
      val source = database.dataSource
      migrate(source)
      seedPlant(source, plant)
      val photos = SqlitePhotoStore.make(database.transactor)
      assertEquals(photos.add(existing), InsertPhotoResult.Added(existing))
      val readOnlyPhotos = SqlitePhotoStore.make(Transactor(source, connectionConfig = makeReadOnly))

      val addResult    = readOnlyPhotos.add(newPhoto)
      val removeResult = readOnlyPhotos.remove(existing.id)

      addResult match
        case InsertPhotoResult.AddFailed(_) => ()
        case other                          => fail(s"expected AddFailed, got $other")
      removeResult match
        case DeletePhotoResult.RemoveFailed(_) => ()
        case other                             => fail(s"expected RemoveFailed, got $other")

  test("should return a read failure when the schema is unavailable"):
    val plant  = PlantId(buildUuid(1).toString)
    val window = PhotoWindow(offset = 0, size = 10)

    Using.resource(openDatabase): database =>
      val photos = SqlitePhotoStore.make(database.transactor)

      val page = photos.list(plant, window)

      page match
        case ListPhotosResult.ReadFailed(_) => ()
        case other                          => fail(s"expected ReadFailed, got $other")

  private def openDatabase =
    Sqlite.make(SqliteHelpers.lockTimeout).connect(SqliteLocation.InMemory(UUID.randomUUID().toString))

  private def migrate(source: DataSource): Unit =
    val _ = Flyway.configure().dataSource(source).load().migrate()

  private def seedPlant(source: DataSource, plant: PlantId): Unit =
    execute(
      source,
      "insert into plant (id, species, location, status, substrate, registered_at) values (?, 'Ficus', 'Balcony', 'Active', '[]', ?)",
      plant.value,
      sqliteInstant.format(Instant.EPOCH)
    )
