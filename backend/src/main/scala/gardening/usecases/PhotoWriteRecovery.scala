package gardening.usecases

import gardening.ports.PhotoContentStore.{PhotoWriteResult, PhotoReadResult}
import gardening.ports.PhotoWriteJournal.{PhotoJournalWriteResult, PhotoJournalListResult}
import gardening.ports.PhotoStore.{InsertPhotoResult, DeletePhotoResult}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.{PhotoStore, PhotoContentStore, PhotoWriteJournal}
import gardening.capabilities.Logger

import language.experimental.captureChecking

trait PhotoWriteRecovery:
  def reconcile(): Unit

object PhotoWriteRecovery:

  def make(using
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
      journal: PhotoWriteJournal^
  )(using log: Logger^): PhotoWriteRecovery^{store, contentStore, journal, log} =
    new LivePhotoWriteRecovery

  final private class LivePhotoWriteRecovery(using
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
      journal: PhotoWriteJournal^
  )(using log: Logger^) extends PhotoWriteRecovery:

    override def reconcile(): Unit =
      journal.list() match
        case PhotoJournalListResult.ListFailed(reason) => log.error("reconcile photo write journal", reason)
        case PhotoJournalListResult.Listed(intents)    => intents.foreach(reconcileIntent)

    private def reconcileIntent(intent: PhotoWriteIntent): Unit = intent match
      case add: PhotoWriteIntent.Add       => reconcileAdd(add)
      case remove: PhotoWriteIntent.Remove => reconcileRemove(remove)

    private def reconcileAdd(intent: PhotoWriteIntent.Add): Unit = intent.status match
      case PhotoWriteIntentStatus.Done    => discard(intent.key)
      case PhotoWriteIntentStatus.Pending =>
        (contentStore.get(intent.photoId, PhotoVariant.Original), contentStore.get(intent.photoId, PhotoVariant.Thumbnail)) match
          case (_: PhotoReadResult.Read, _: PhotoReadResult.Read) => finishAdd(intent)
          case _                                                  => discardPartialContent(intent.key, intent.photoId)

    private def finishAdd(intent: PhotoWriteIntent.Add): Unit =
      store.addPhoto(PlantPhoto(intent.photoId, intent.plantId, intent.capturedAt)) match
        case _: InsertPhotoResult.Added =>
          journal.markDone(intent.key) match
            case PhotoJournalWriteResult.Recorded             => ()
            case PhotoJournalWriteResult.RecordFailed(reason) => log.error("mark photo write intent done", reason)
        case InsertPhotoResult.PlantMissing | _: InsertPhotoResult.AddFailed => discardPartialContent(intent.key, intent.photoId)

    private def reconcileRemove(intent: PhotoWriteIntent.Remove): Unit =
      store.removePhoto(intent.photoId) match
        case _: DeletePhotoResult.Removed | DeletePhotoResult.PhotoMissing =>
          contentStore.delete(intent.photoId) match
            case PhotoWriteResult.Written             => discard(intent.key)
            case PhotoWriteResult.WriteFailed(reason) => log.error("recover photo removal content cleanup", reason)
        case DeletePhotoResult.RemoveFailed(reason) => log.error("recover photo removal", reason)

    private def discardPartialContent(key: String, photoId: PhotoId): Unit =
      contentStore.delete(photoId) match
        case PhotoWriteResult.Written             => discard(key)
        case PhotoWriteResult.WriteFailed(reason) => log.error("recover photo write intent content cleanup", reason)

    private def discard(key: String): Unit =
      journal.discard(key) match
        case PhotoJournalWriteResult.Recorded             => ()
        case PhotoJournalWriteResult.RecordFailed(reason) => log.error("discard photo write intent", reason)
