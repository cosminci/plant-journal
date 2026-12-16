package gardening.usecases

import cats.syntax.either.*
import cats.syntax.eq.*
import gardening.capabilities.Clock
import gardening.capabilities.IdGenerator
import gardening.capabilities.Logger
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PhotoContentStore
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoContentStore.PhotoWriteResult
import gardening.ports.PhotoStore
import gardening.ports.PhotoStore.DeletePhotoResult
import gardening.ports.PhotoStore.InsertPhotoResult
import gardening.ports.PhotoStore.ListPhotosResult
import gardening.ports.PhotoThumbnailGenerator
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import gardening.ports.PhotoWriteJournal
import gardening.ports.PhotoWriteJournal.PhotoJournalFindResult
import gardening.ports.PhotoWriteJournal.PhotoJournalWriteResult

import scala.util.chaining.scalaUtilChainingOps

import PhotoManager.AddPhotoResult
import PhotoManager.RemovePhotoResult
import language.experimental.captureChecking

trait PhotoManager:
  def add(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult
  def remove(photo: PhotoId): RemovePhotoResult
  def list(plant: PlantId, window: PhotoWindow): ListPhotosResult
  def readContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult

object PhotoManager:

  enum AddPhotoResult:
    case Added(photo: PlantPhoto)
    case PlantMissing
    case UploadInProgress, KeyConflict
    case AddFailed(reason: Throwable)

  enum RemovePhotoResult:
    case Removed(photo: PlantPhoto)
    case PhotoMissing
    case RemoveFailed(reason: Throwable)

  def make(using
      photos: PhotoStore^,
      photoFiles: PhotoContentStore^,
      journal: PhotoWriteJournal^,
      thumbnails: PhotoThumbnailGenerator^,
      ids: IdGenerator^,
      clock: Clock^
  )(using log: Logger^): PhotoManager^{photos, photoFiles, journal, thumbnails, ids, clock, log} =
    new LivePhotoManager

  final private class LivePhotoManager(using
      photos: PhotoStore^,
      photoFiles: PhotoContentStore^,
      journal: PhotoWriteJournal^,
      thumbnails: PhotoThumbnailGenerator^,
      ids: IdGenerator^,
      clock: Clock^
  )(using log: Logger^) extends PhotoManager:

    override def add(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult =
      val addResult =
        for
          _             <- rejectExistingIntent(plant, idempotencyKey)
          derived       <- deriveThumbnail(content)
          persistResult <- persistNewPhoto(plant, content, derived, idempotencyKey)
        yield persistResult
      addResult.merge

    private def persistNewPhoto(plant: PlantId, content: PhotoContent, derived: PhotoContent, key: String) =
      val photo = PlantPhoto(PhotoId(ids.nextId()), plant, clock.now())
      for
        _              <- recordIntent(key, photo)
        _              <- writeContent(photo, content, derived, key)
        metadataResult <- persistMetadata(photo, key)
      yield metadataResult

    private def rejectExistingIntent(plant: PlantId, key: String) =
      journal.findByKey(key) match
        case PhotoJournalFindResult.FindFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoJournalFindResult.Found(intent: PhotoWriteIntent.Add) if intent.plantId.value === plant.value =>
          intent.status match
            case PhotoWriteIntentStatus.Done =>
              val added = PlantPhoto(intent.photoId, intent.plantId, intent.capturedAt)
              AddPhotoResult.Added(added).tap(_ => log.info(s"photo add retried idempotencyKey=$key")).asLeft
            case PhotoWriteIntentStatus.Pending =>
              AddPhotoResult.UploadInProgress.asLeft
        case _: PhotoJournalFindResult.Found => AddPhotoResult.KeyConflict.asLeft
        case PhotoJournalFindResult.NotFound => ().asRight

    private def deriveThumbnail(content: PhotoContent) =
      thumbnails.derive(content) match
        case ThumbnailDerivationResult.DerivationFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case ThumbnailDerivationResult.Derived(derivedThumbnail) => derivedThumbnail.asRight

    private def recordIntent(key: String, photo: PlantPhoto) =
      journal.recordAdd(key, photo.plantId, photo.capturedAt, photo.id) match
        case PhotoWriteJournal.RecordAddResult.RecordFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoWriteJournal.RecordAddResult.KeyExists => AddPhotoResult.KeyConflict.asLeft
        case PhotoWriteJournal.RecordAddResult.Recorded  => ().asRight

    private def writeContent(photo: PlantPhoto, content: PhotoContent, derived: PhotoContent, key: String) =
      photoFiles.store(photo.id, content, derived) match
        case PhotoWriteResult.WriteFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoWriteResult.Written => ().asRight

    private def persistMetadata(photo: PlantPhoto, key: String) =
      photos.add(photo) match
        case InsertPhotoResult.Added(added) =>
          logJournalFailure("mark photo write intent done")(journal.markDone(key))
          log.info(s"photo added ${added.id.value}")
          AddPhotoResult.Added(added).asRight
        case InsertPhotoResult.PlantMissing =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          compensateContentDeleteAfterMissingPlant(photo.id).asLeft
        case InsertPhotoResult.AddFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          compensateContentDeleteAfterAddFailed(photo.id, reason).asLeft

    override def remove(photo: PhotoId): RemovePhotoResult =
      val removalResult =
        for
          key          <- recordRemoveIntent(photo)
          removed      <- removeMetadata(photo, key)
          deleteResult <- deleteContent(removed, key)
        yield deleteResult
      removalResult.merge

    private def recordRemoveIntent(photo: PhotoId) =
      journal.recordRemove(photo) match
        case PhotoWriteJournal.RecordRemoveResult.RecordFailed(reason) =>
          RemovePhotoResult.RemoveFailed(reason).tap(_ => log.error("remove photo", reason)).asLeft
        case PhotoWriteJournal.RecordRemoveResult.Recorded(key) => key.asRight

    private def removeMetadata(photo: PhotoId, key: String) =
      photos.remove(photo) match
        case DeletePhotoResult.PhotoMissing =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          RemovePhotoResult.PhotoMissing.asLeft
        case DeletePhotoResult.RemoveFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          RemovePhotoResult.RemoveFailed(reason).tap(_ => log.error("remove photo", reason)).asLeft
        case DeletePhotoResult.Removed(removed) => removed.asRight

    private def deleteContent(removed: PlantPhoto, key: String) =
      photoFiles.delete(removed.id) match
        case PhotoWriteResult.Written =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          log.info(s"photo removed ${removed.id.value}")
          RemovePhotoResult.Removed(removed).asRight
        case PhotoWriteResult.WriteFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          compensateMetadataRestore(removed, reason).asLeft

    override def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
      photos.list(plant, window).tap:
        case ListPhotosResult.ReadFailed(reason) => log.error("get photos", reason)
        case _                                   => ()

    override def readContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
      photoFiles.read(photo, variant).tap:
        case PhotoReadResult.ReadFailed(reason) => log.error("get photo content", reason)
        case _                                  => ()

    private def logJournalFailure(operation: String)(writeResult: PhotoJournalWriteResult) = writeResult match
      case PhotoJournalWriteResult.RecordFailed(reason) => log.error(operation, reason)
      case PhotoJournalWriteResult.IntentMissing        => log.error(s"$operation: photo write intent is missing")
      case PhotoJournalWriteResult.Recorded             => ()

    private def compensateContentDeleteAfterMissingPlant(photoId: PhotoId) =
      photoFiles.delete(photoId) match
        case PhotoWriteResult.Written                         => AddPhotoResult.PlantMissing
        case PhotoWriteResult.WriteFailed(compensationReason) =>
          reportAddCompensationFailure(RuntimeException("plant missing while adding photo"), compensationReason)

    private def compensateContentDeleteAfterAddFailed(photoId: PhotoId, reason: Throwable) =
      photoFiles.delete(photoId) match
        case PhotoWriteResult.Written =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason))
        case PhotoWriteResult.WriteFailed(compensationReason) =>
          reportAddCompensationFailure(reason, compensationReason)

    private def reportAddCompensationFailure(reason: Throwable, compensationReason: Throwable) =
      val compensationFailure = RuntimeException("photo content persisted but metadata write failed and compensation failed", reason)
      compensationFailure.addSuppressed(compensationReason)
      AddPhotoResult.AddFailed(compensationFailure).tap(_ => log.error("add photo", compensationFailure))

    private def compensateMetadataRestore(photo: PlantPhoto, contentDeleteReason: Throwable) =
      photos.add(photo) match
        case _: InsertPhotoResult.Added =>
          RemovePhotoResult.RemoveFailed(contentDeleteReason).tap(_ => log.error("remove photo", contentDeleteReason))
        case InsertPhotoResult.PlantMissing =>
          reportRemoveCompensationFailure(contentDeleteReason, RuntimeException("plant missing while restoring photo metadata"))
        case InsertPhotoResult.AddFailed(compensationCause) =>
          reportRemoveCompensationFailure(contentDeleteReason, compensationCause)

    private def reportRemoveCompensationFailure(reason: Throwable, compensationReason: Throwable) =
      val compensationFailure = RuntimeException("photo metadata removed but content deletion failed and compensation failed", reason)
      compensationFailure.addSuppressed(compensationReason)
      RemovePhotoResult.RemoveFailed(compensationFailure).tap(_ => log.error("remove photo", compensationFailure))
