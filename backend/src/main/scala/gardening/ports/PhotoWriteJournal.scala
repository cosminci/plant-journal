package gardening.ports

import PhotoWriteJournal.{PhotoJournalWriteResult, PhotoJournalFindResult, PhotoJournalListResult}
import gardening.domain.PlantId
import gardening.domain.plants.*

import java.time.Instant

trait PhotoWriteJournal:
  def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoJournalWriteResult
  def recordRemove(photo: PhotoId): PhotoJournalWriteResult
  def markDone(key: String): PhotoJournalWriteResult
  def discard(key: String): PhotoJournalWriteResult
  def findByKey(key: String): PhotoJournalFindResult
  def list(): PhotoJournalListResult

object PhotoWriteJournal:

  enum PhotoJournalWriteResult:
    case Recorded
    case RecordFailed(reason: Throwable)

  enum PhotoJournalFindResult:
    case NotFound
    case Found(intent: PhotoWriteIntent)
    case FindFailed(reason: Throwable)

  enum PhotoJournalListResult:
    case Listed(intents: Vector[PhotoWriteIntent])
    case ListFailed(reason: Throwable)
