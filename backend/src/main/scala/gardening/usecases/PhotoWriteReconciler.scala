package gardening.usecases

import gardening.capabilities.Logger
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PhotoContentStore
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoContentStore.PhotoWriteResult
import gardening.ports.PhotoStore
import gardening.ports.PhotoStore.DeletePhotoResult
import gardening.ports.PhotoStore.InsertPhotoResult
import gardening.ports.PhotoWriteJournal
import gardening.ports.PhotoWriteJournal.PhotoJournalListResult
import gardening.ports.PhotoWriteJournal.PhotoJournalWriteResult

import language.experimental.captureChecking

trait PhotoWriteReconciler:
  def reconcile(): PhotoWriteReconciler.ReconcileResult

object PhotoWriteReconciler:

  enum ReconcileResult:
    case Listed(outcomes: Vector[IntentOutcome])
    case ListFailed(reason: Throwable)

  enum IntentOutcome:
    case Reconciled(key: String)
    case IntentMissing(key: String)
    case ReconcileFailed(key: String, reason: Throwable)

  import IntentOutcome.*

  def make(using
      photos: PhotoStore^,
      photoFiles: PhotoContentStore^,
      journal: PhotoWriteJournal^
  )(using log: Logger^): PhotoWriteReconciler^{photos, photoFiles, journal, log} =
    new LivePhotoWriteReconciler

  final private class LivePhotoWriteReconciler(using
      photos: PhotoStore^,
      photoFiles: PhotoContentStore^,
      journal: PhotoWriteJournal^
  )(using log: Logger^) extends PhotoWriteReconciler:

    override def reconcile(): ReconcileResult =
      journal.list() match
        case PhotoJournalListResult.ListFailed(reason) =>
          log.error("reconcile photo write journal", reason)
          ReconcileResult.ListFailed(reason)
        case PhotoJournalListResult.Listed(intents) => ReconcileResult.Listed(intents.map(reconcileIntent))

    private def reconcileIntent(intent: PhotoWriteIntent) = intent match
      case add: PhotoWriteIntent.Add       => reconcileAdd(add)
      case remove: PhotoWriteIntent.Remove => reconcileRemove(remove)

    private def reconcileAdd(intent: PhotoWriteIntent.Add) = intent.status match
      case PhotoWriteIntentStatus.Done    => discard(intent.key)
      case PhotoWriteIntentStatus.Pending =>
        (photoFiles.read(intent.photoId, PhotoVariant.Original), photoFiles.read(intent.photoId, PhotoVariant.Thumbnail)) match
          case (_: PhotoReadResult.Read, _: PhotoReadResult.Read) => finishAdd(intent)
          case _                                                  => discardPartialContent(intent.key, intent.photoId)

    private def finishAdd(intent: PhotoWriteIntent.Add) =
      photos.add(PlantPhoto(intent.photoId, intent.plantId, intent.capturedAt)) match
        case _: InsertPhotoResult.Added =>
          resolveJournalWrite(intent.key, "mark photo write intent done", journal.markDone(intent.key))
        case InsertPhotoResult.PlantMissing | _: InsertPhotoResult.AddFailed => discardPartialContent(intent.key, intent.photoId)

    private def reconcileRemove(intent: PhotoWriteIntent.Remove) =
      photos.remove(intent.photoId) match
        case _: DeletePhotoResult.Removed | DeletePhotoResult.PhotoMissing =>
          photoFiles.delete(intent.photoId) match
            case PhotoWriteResult.Written             => discard(intent.key)
            case PhotoWriteResult.WriteFailed(reason) => reportReconciliationFailure(intent.key, "recover photo removal content cleanup", reason)
        case DeletePhotoResult.RemoveFailed(reason) => reportReconciliationFailure(intent.key, "recover photo removal", reason)

    private def discardPartialContent(key: String, photoId: PhotoId) =
      photoFiles.delete(photoId) match
        case PhotoWriteResult.Written             => discard(key)
        case PhotoWriteResult.WriteFailed(reason) => reportReconciliationFailure(key, "recover photo write intent content cleanup", reason)

    private def discard(key: String) = resolveJournalWrite(key, "discard photo write intent", journal.discard(key))

    private def resolveJournalWrite(key: String, action: String, result: PhotoJournalWriteResult) = result match
      case PhotoJournalWriteResult.Recorded             => Reconciled(key)
      case PhotoJournalWriteResult.RecordFailed(reason) => reportReconciliationFailure(key, action, reason)
      case PhotoJournalWriteResult.IntentMissing        =>
        log.error(s"$action: photo write intent is missing")
        IntentMissing(key)

    private def reportReconciliationFailure(key: String, action: String, reason: Throwable) =
      log.error(action, reason)
      ReconcileFailed(key, reason)
