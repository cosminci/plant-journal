package gardening.adapters.sqlite

import cats.syntax.either.*
import cats.syntax.eq.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.usecases.photos.PhotoWriteJournal
import gardening.usecases.photos.PhotoWriteJournal.*

import java.time.Instant
import java.util.UUID
import scala.util.Try

import Codecs.given

object SqlitePhotoWriteJournal:

  def make(transactor: Transactor): PhotoWriteJournal = LiveSqlitePhotoWriteJournal(transactor)

  final private class LiveSqlitePhotoWriteJournal(transactor: Transactor) extends PhotoWriteJournal:

    override def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): RecordAddResult =
      try
        val count = transact(transactor):
          sql"""insert into photo_write_intent (key, operation, status, plant_id, captured_at, photo_id)
                values ($idempotencyKey, 'Add', ${PhotoWriteIntentStatus.Pending}, $plant, $capturedAt, $photo)
                on conflict(key) do nothing"""
            .update.run()
        if count === 0 then RecordAddResult.KeyExists else RecordAddResult.Recorded
      catch case error: SqlException => RecordAddResult.RecordFailed(error)

    override def recordRemove(photo: PhotoId): RecordRemoveResult =
      val key = photo.value.toString
      try
        transact(transactor):
          sql"""insert into photo_write_intent (key, operation, status, photo_id)
                values ($key, 'Remove', ${PhotoWriteIntentStatus.Pending}, $photo)""".update.run()
        RecordRemoveResult.Recorded(key)
      catch case error: SqlException => RecordRemoveResult.RecordFailed(error)

    override def markDone(key: String): PhotoJournalWriteResult =
      try
        val rowsUpdated = transact(transactor):
          sql"update photo_write_intent set status = ${PhotoWriteIntentStatus.Done} where key = $key".update.run()
        toJournalWriteResult(rowsUpdated)
      catch case error: SqlException => PhotoJournalWriteResult.RecordFailed(error)

    override def discard(key: String): PhotoJournalWriteResult =
      try
        val rowsDeleted = transact(transactor):
          sql"delete from photo_write_intent where key = $key".update.run()
        toJournalWriteResult(rowsDeleted)
      catch case error: SqlException => PhotoJournalWriteResult.RecordFailed(error)

    private def toJournalWriteResult(affectedRows: Int) =
      if affectedRows > 0 then PhotoJournalWriteResult.Recorded else PhotoJournalWriteResult.IntentMissing

    override def findByKey(key: String): PhotoJournalFindResult =
      try
        connect(transactor)(readIntents(sql"key = $key").headOption) match
          case None         => PhotoJournalFindResult.NotFound
          case Some(intent) => PhotoJournalFindResult.Found(intent)
      catch case error: SqlException => PhotoJournalFindResult.FindFailed(error)

    override def list(): PhotoJournalListResult =
      try PhotoJournalListResult.Listed(connect(transactor)(readIntents(sql"true")))
      catch case error: SqlException => PhotoJournalListResult.ListFailed(error)

    private def readIntents(filter: Frag)(using DbCon): Vector[PhotoWriteIntent] =
      sql"select key, status, plant_id, captured_at, photo_id from photo_write_intent where operation = 'Add' and $filter"
        .query[PhotoWriteIntent.Add].run() ++
        sql"select key, status, photo_id from photo_write_intent where operation = 'Remove' and $filter"
          .query[PhotoWriteIntent.Remove].run()

  private given DbCodec[PhotoWriteIntentStatus] = DbCodec[String].biMap(PhotoWriteIntentStatus.valueOf, _.productPrefix)

  private given DbCodec[PhotoId] = DbCodec[String].biMap(decodePhotoId, _.value.toString)

  private def decodePhotoId(value: String) =
    PhotoId(decodeOrThrowCorruption(Try(UUID.fromString(value)).toEither.leftMap(_ => RuntimeException(s"invalid stored photo id: $value"))))

  private given DbCodec[PhotoWriteIntent.Add]    = DbCodec.derived
  private given DbCodec[PhotoWriteIntent.Remove] = DbCodec.derived
