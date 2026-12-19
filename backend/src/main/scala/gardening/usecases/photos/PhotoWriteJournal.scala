package gardening.usecases.photos

import gardening.domain.PlantId
import gardening.domain.plants.*

import java.time.Instant

import PhotoWriteJournal.*

trait PhotoWriteJournal:
  def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): RecordAddResult
  def recordRemove(photo: PhotoId): RecordRemoveResult
  def markDone(key: String): PhotoJournalWriteResult
  def discard(key: String): PhotoJournalWriteResult
  def findByKey(key: String): PhotoJournalFindResult
  def list(): PhotoJournalListResult

object PhotoWriteJournal:

  enum PhotoWriteIntentStatus:
    case Pending, Done

  enum PhotoWriteIntent(val key: String, val status: PhotoWriteIntentStatus):
    case Add(override val key: String, override val status: PhotoWriteIntentStatus, plantId: PlantId, capturedAt: Instant, photoId: PhotoId)
        extends PhotoWriteIntent(key, status)
    case Remove(override val key: String, override val status: PhotoWriteIntentStatus, photoId: PhotoId) extends PhotoWriteIntent(key, status)

  enum RecordAddResult:
    case Recorded, KeyExists
    case RecordFailed(reason: Throwable)

  enum RecordRemoveResult:
    case Recorded(key: String)
    case RecordFailed(reason: Throwable)

  enum PhotoJournalWriteResult:
    case Recorded, IntentMissing
    case RecordFailed(reason: Throwable)

  enum PhotoJournalFindResult:
    case NotFound
    case Found(intent: PhotoWriteIntent)
    case FindFailed(reason: Throwable)

  enum PhotoJournalListResult:
    case Listed(intents: Vector[PhotoWriteIntent])
    case ListFailed(reason: Throwable)
