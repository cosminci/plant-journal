package gardening.adapters.sqlite

import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PhotoWriteJournal
import gardening.ports.PhotoWriteJournal.*

import java.time.Instant
import java.util.UUID
import scala.util.Try

object SqlitePhotoWriteJournal:

  def make(transactor: Transactor): PhotoWriteJournal = LiveSqlitePhotoWriteJournal(transactor)

  final private class LiveSqlitePhotoWriteJournal(transactor: Transactor) extends PhotoWriteJournal:

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): RecordAddResult =
      try
        val count = transact(transactor):
          sql"""insert into photo_write_intent (key, operation, status, plant_id, captured_at, photo_id)
                values ($idempotencyKey, 'Add', 'Pending', ${plant.value}, ${sqliteInstant.format(capturedAt)}, ${photo.value.toString})
                on conflict(key) do nothing"""
            .update.run()
        if count === 0 then RecordAddResult.KeyExists else RecordAddResult.Recorded
      catch case error: SqlException => RecordAddResult.RecordFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def recordRemove(photo: PhotoId): RecordRemoveResult =
      val key = photo.value.toString
      try
        transact(transactor):
          sql"""insert into photo_write_intent (key, operation, status, photo_id)
                values ($key, 'Remove', 'Pending', $key)""".update.run()
        RecordRemoveResult.Recorded(key)
      catch case error: SqlException => RecordRemoveResult.RecordFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def markDone(key: String): PhotoJournalWriteResult =
      try
        val rowsUpdated = transact(transactor):
          sql"update photo_write_intent set status = 'Done' where key = $key".update.run()
        toJournalWriteResult(rowsUpdated)
      catch case error: SqlException => PhotoJournalWriteResult.RecordFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def discard(key: String): PhotoJournalWriteResult =
      try
        val rowsDeleted = transact(transactor):
          sql"delete from photo_write_intent where key = $key".update.run()
        toJournalWriteResult(rowsDeleted)
      catch case error: SqlException => PhotoJournalWriteResult.RecordFailed(error)

    private def toJournalWriteResult(affectedRows: Int) =
      if affectedRows > 0 then PhotoJournalWriteResult.Recorded else PhotoJournalWriteResult.IntentMissing

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def findByKey(key: String): PhotoJournalFindResult =
      try
        val maybeIntentRow = connect(transactor):
          sql"select key, operation, status, photo_id, plant_id, captured_at from photo_write_intent where key = $key"
            .query[PhotoWriteIntentRow].run().headOption
        maybeIntentRow match
          case None      => PhotoJournalFindResult.NotFound
          case Some(row) => PhotoJournalFindResult.Found(decodeOrThrowCorruption(toIntent(row)))
      catch
        case error: SqlException       => PhotoJournalFindResult.FindFailed(error)
        case error: DatabaseCorruption => PhotoJournalFindResult.FindFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def list(): PhotoJournalListResult =
      try
        val rows = connect(transactor):
          sql"select key, operation, status, photo_id, plant_id, captured_at from photo_write_intent".query[PhotoWriteIntentRow].run()
        PhotoJournalListResult.Listed(decodeOrThrowCorruption(rows.traverse(toIntent)))
      catch
        case error: SqlException       => PhotoJournalListResult.ListFailed(error)
        case error: DatabaseCorruption => PhotoJournalListResult.ListFailed(error)

    private def toIntent(row: PhotoWriteIntentRow) =
      parseWriteStatus(row.status).flatMap:
        status =>
          row.operation match
            case "Add"    => toAddIntent(row, status)
            case "Remove" => toRemoveIntent(row, status)
            // A CHECK constraint on this column makes every other stored value unreachable.
            // $COVERAGE-OFF$
            case other => RuntimeException(s"invalid stored photo write intent operation: $other").asLeft[PhotoWriteIntent]
            // $COVERAGE-ON$

    private def toAddIntent(row: PhotoWriteIntentRow, status: PhotoWriteIntentStatus) =
      for
        plantId    <- requireColumn(row.maybePlantId, s"add photo write intent ${row.key} is missing plant_id").map(PlantId.apply)
        capturedAt <- requireColumn(row.maybeCapturedAt, s"add photo write intent ${row.key} is missing captured_at").flatMap(parseCapturedAt)
        photoId    <- requireColumn(row.maybePhotoId, s"add photo write intent ${row.key} is missing photo_id").flatMap(parsePhotoId)
      yield PhotoWriteIntent.Add(row.key, status, plantId, capturedAt, photoId)

    private def toRemoveIntent(row: PhotoWriteIntentRow, status: PhotoWriteIntentStatus) =
      requireColumn(row.maybePhotoId, s"remove photo write intent ${row.key} is missing photo_id")
        .flatMap(parsePhotoId)
        .map(PhotoWriteIntent.Remove(row.key, status, _))

    private def requireColumn(maybeColumnValue: Option[String], message: String) =
      maybeColumnValue.toRight(RuntimeException(message))

    private def parseWriteStatus(value: String) = value match
      case "Pending" => PhotoWriteIntentStatus.Pending.asRight[Throwable]
      case "Done"    => PhotoWriteIntentStatus.Done.asRight[Throwable]
      // A CHECK constraint on this column makes every other stored value unreachable.
      // $COVERAGE-OFF$
      case other => RuntimeException(s"invalid stored photo write intent status: $other").asLeft[PhotoWriteIntentStatus]
      // $COVERAGE-ON$

    private def parsePhotoId(value: String) =
      Try(PhotoId(UUID.fromString(value))).toEither.left.map(_ => RuntimeException(s"invalid stored photo write intent photo id: $value"))

    private def parseCapturedAt(value: String) =
      Try(Instant.parse(value)).toEither.left.map(_ => RuntimeException(s"invalid stored photo write intent capturedAt: $value"))

  private case class PhotoWriteIntentRow(
      key: String,
      operation: String,
      status: String,
      maybePhotoId: Option[String],
      maybePlantId: Option[String],
      maybeCapturedAt: Option[String]
  ) derives DbCodec
