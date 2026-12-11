package gardening.usecases

import gardening.ports.PhotoContentStore.{PhotoWriteResult, PhotoReadResult}
import gardening.ports.PhotoWriteJournal.{PhotoJournalWriteResult, PhotoJournalListResult}
import gardening.ports.PhotoStore.{InsertPhotoResult, DeletePhotoResult}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.{PhotoStore, PhotoContentStore, PhotoWriteJournal}
import gardening.capabilities.Logger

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
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
      journal: PhotoWriteJournal^
  )(using log: Logger^): PhotoWriteReconciler^{store, contentStore, journal, log} =
    new LivePhotoWriteReconciler

  final private class LivePhotoWriteReconciler(using
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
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
        (contentStore.get(intent.photoId, PhotoVariant.Original), contentStore.get(intent.photoId, PhotoVariant.Thumbnail)) match
          case (_: PhotoReadResult.Read, _: PhotoReadResult.Read) => finishAdd(intent)
          case _                                                  => discardPartialContent(intent.key, intent.photoId)

    private def finishAdd(intent: PhotoWriteIntent.Add) =
      store.addPhoto(PlantPhoto(intent.photoId, intent.plantId, intent.capturedAt)) match
        case _: InsertPhotoResult.Added =>
          resolveJournalWrite(intent.key, "mark photo write intent done", journal.markDone(intent.key))
        case InsertPhotoResult.PlantMissing | _: InsertPhotoResult.AddFailed => discardPartialContent(intent.key, intent.photoId)

    private def reconcileRemove(intent: PhotoWriteIntent.Remove) =
      store.removePhoto(intent.photoId) match
        case _: DeletePhotoResult.Removed | DeletePhotoResult.PhotoMissing =>
          contentStore.delete(intent.photoId) match
            case PhotoWriteResult.Written             => discard(intent.key)
            case PhotoWriteResult.WriteFailed(reason) => reportReconciliationFailure(intent.key, "recover photo removal content cleanup", reason)
        case DeletePhotoResult.RemoveFailed(reason) => reportReconciliationFailure(intent.key, "recover photo removal", reason)

    private def discardPartialContent(key: String, photoId: PhotoId) =
      contentStore.delete(photoId) match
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
