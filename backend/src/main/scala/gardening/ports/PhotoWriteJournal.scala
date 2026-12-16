package gardening.ports

import gardening.domain.PlantId
import gardening.domain.plants.*

import java.time.Instant

import PhotoWriteJournal.PhotoJournalWriteResult
import PhotoWriteJournal.PhotoJournalFindResult
import PhotoWriteJournal.PhotoJournalListResult
import PhotoWriteJournal.RecordAddResult
import PhotoWriteJournal.RecordRemoveResult

trait PhotoWriteJournal:
  def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): RecordAddResult
  def recordRemove(photo: PhotoId): RecordRemoveResult
  def markDone(key: String): PhotoJournalWriteResult
  def discard(key: String): PhotoJournalWriteResult
  def findByKey(key: String): PhotoJournalFindResult
  def list(): PhotoJournalListResult

object PhotoWriteJournal:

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
