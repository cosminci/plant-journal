package gardening.adapters.sqlite

import cats.syntax.eq.*
import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PhotoStore
import gardening.ports.PhotoStore.{DeletePhotoResult, InsertPhotoResult, ListPhotosResult}
import org.sqlite.{SQLiteErrorCode, SQLiteException}

import java.time.Instant
import java.util.UUID
import scala.util.Try

object SqlitePhotoStore:

  def make(transactor: Transactor): PhotoStore = LiveSqlitePhotoStore(transactor)

  final private class LiveSqlitePhotoStore(transactor: Transactor) extends PhotoStore:

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def add(photo: PlantPhoto): InsertPhotoResult =
      try
        transact(transactor):
          sql"""insert into plant_photo (id, plant_id, captured_at)
                values (${photo.id.value.toString}, ${photo.plantId.value}, ${sqliteInstant.format(photo.capturedAt)})""".update.run()
        InsertPhotoResult.Added(photo)
      catch
        case error: SqlException =>
          error.getCause match
            case sqlite: SQLiteException if sqlite.getResultCode.code === SQLiteErrorCode.SQLITE_CONSTRAINT_FOREIGNKEY.code =>
              InsertPhotoResult.PlantMissing
            case _ => InsertPhotoResult.AddFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def remove(photo: PhotoId): DeletePhotoResult =
      try
        transact(transactor):
          val query = sql"delete from plant_photo where id = ${photo.value.toString} returning id, plant_id, captured_at"
          query.query[PlantPhotoRow].run().headOption match
            case None      => DeletePhotoResult.PhotoMissing
            case Some(row) => DeletePhotoResult.Removed(decodeOrThrowCorruption(toPhoto(row)))
      catch
        case error: SqlException       => DeletePhotoResult.RemoveFailed(error)
        case error: DatabaseCorruption => DeletePhotoResult.RemoveFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
      try
        val readSize    = window.size + 1
        val offset: Int = window.offset
        val rows        = connect(transactor):
          sql"""select id, plant_id, captured_at from plant_photo
                where plant_id = ${plant.value}
                order by captured_at desc, id desc
                limit $readSize offset $offset""".query[PlantPhotoRow].run()
        val photos = decodeOrThrowCorruption(rows.traverse(toPhoto))
        ListPhotosResult.Read(PhotoPage(photos.take(window.size), photos.sizeIs > window.size))
      catch
        case error: SqlException       => ListPhotosResult.ReadFailed(error)
        case error: DatabaseCorruption => ListPhotosResult.ReadFailed(error)

    private def toPhoto(row: PlantPhotoRow) =
      for
        ts <- Try(Instant.parse(row.capturedAt)).toEither.left.map(_ => RuntimeException(s"invalid stored photo capturedAt: ${row.capturedAt}"))
        id <- Try(UUID.fromString(row.id)).toEither.left.map(_ => RuntimeException(s"invalid stored photo id: ${row.id}"))
      yield PlantPhoto(PhotoId(id), PlantId(row.plantId), ts)

  private case class PlantPhotoRow(id: String, plantId: String, capturedAt: String) derives DbCodec
