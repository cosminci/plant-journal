package gardening.usecases

import cats.syntax.eq.*

import gardening.ports.PhotoContentStore.{PhotoWriteResult, PhotoReadResult}
import gardening.ports.PhotoStore.{DeletePhotoResult, GetPhotosResult, InsertPhotoResult}
import gardening.ports.PhotoWriteJournal.{PhotoJournalWriteResult, PhotoJournalFindResult}
import PhotoManager.{AddPhotoResult, RemovePhotoResult}
import gardening.ports.PhotoThumbnailGenerator
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import cats.syntax.either.*
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.{PhotoStore, PhotoContentStore, PhotoWriteJournal}
import gardening.capabilities.{IdGenerator, Clock, Logger}

import language.experimental.captureChecking

import scala.util.chaining.scalaUtilChainingOps

trait PhotoManager:
  def addPhoto(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult
  def removePhoto(photo: PhotoId): RemovePhotoResult
  def getPhotos(plant: PlantId, window: PhotoWindow): GetPhotosResult
  def getPhotoContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult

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
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
      journal: PhotoWriteJournal^,
      thumbnail: PhotoThumbnailGenerator^,
      idGen: IdGenerator^,
      clock: Clock^
  )(using log: Logger^): PhotoManager^{store, contentStore, journal, thumbnail, idGen, clock, log} =
    new LivePhotoManager

  final private class LivePhotoManager(using
      store: PhotoStore^,
      contentStore: PhotoContentStore^,
      journal: PhotoWriteJournal^,
      thumbnail: PhotoThumbnailGenerator^,
      idGen: IdGenerator^,
      clock: Clock^
  )(using log: Logger^) extends PhotoManager:

    override def addPhoto(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult =
      val addResult =
        for
          _       <- rejectExistingIntent(plant, idempotencyKey)
          derived <- deriveThumbnail(content)
          added   <- persistNewPhoto(plant, content, derived, idempotencyKey)
        yield added
      addResult.merge

    private def persistNewPhoto(plant: PlantId, content: PhotoContent, derived: PhotoContent, key: String) =
      val photo = PlantPhoto(PhotoId(idGen.nextId()), plant, clock.now())
      for
        _     <- recordIntent(key, photo)
        _     <- writeContent(photo, content, derived, key)
        added <- persistMetadata(photo, key)
      yield added

    private def rejectExistingIntent(plant: PlantId, key: String): Either[AddPhotoResult, Unit] =
      journal.findByKey(key) match
        case PhotoJournalFindResult.FindFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoJournalFindResult.Found(op: PhotoWriteIntent.Add) if op.plantId.value === plant.value =>
          op.status match
            case PhotoWriteIntentStatus.Done =>
              val added = PlantPhoto(op.photoId, op.plantId, op.capturedAt)
              AddPhotoResult.Added(added).tap(_ => log.info(s"photo add retried idempotencyKey=$key")).asLeft
            case PhotoWriteIntentStatus.Pending =>
              AddPhotoResult.UploadInProgress.asLeft
        case _: PhotoJournalFindResult.Found => AddPhotoResult.KeyConflict.asLeft
        case PhotoJournalFindResult.NotFound => ().asRight

    private def deriveThumbnail(content: PhotoContent): Either[AddPhotoResult, PhotoContent] =
      thumbnail.derive(content) match
        case ThumbnailDerivationResult.DerivationFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case ThumbnailDerivationResult.Derived(derivedThumbnail) => derivedThumbnail.asRight

    private def recordIntent(key: String, photo: PlantPhoto): Either[AddPhotoResult, Unit] =
      journal.recordAdd(key, photo.plantId, photo.capturedAt, photo.id) match
        case PhotoWriteJournal.RecordAddResult.RecordFailed(reason) =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoWriteJournal.RecordAddResult.KeyExists => AddPhotoResult.KeyConflict.asLeft
        case PhotoWriteJournal.RecordAddResult.Recorded  => ().asRight

    private def writeContent(photo: PlantPhoto, content: PhotoContent, derived: PhotoContent, key: String): Either[AddPhotoResult, Unit] =
      contentStore.put(photo.id, content, derived) match
        case PhotoWriteResult.WriteFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason)).asLeft
        case PhotoWriteResult.Written => ().asRight

    private def persistMetadata(photo: PlantPhoto, key: String): Either[AddPhotoResult, AddPhotoResult] =
      store.addPhoto(photo) match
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

    override def removePhoto(photo: PhotoId): RemovePhotoResult =
      val removalResult =
        for
          key     <- recordRemoveIntent(photo)
          removed <- removeMetadata(photo, key)
          result  <- deleteContent(removed, key)
        yield result
      removalResult.merge

    private def recordRemoveIntent(photo: PhotoId): Either[RemovePhotoResult, String] =
      journal.recordRemove(photo) match
        case PhotoWriteJournal.RecordRemoveResult.RecordFailed(reason) =>
          RemovePhotoResult.RemoveFailed(reason).tap(_ => log.error("remove photo", reason)).asLeft
        case PhotoWriteJournal.RecordRemoveResult.Recorded(key) => key.asRight

    private def removeMetadata(photo: PhotoId, key: String): Either[RemovePhotoResult, PlantPhoto] =
      store.removePhoto(photo) match
        case DeletePhotoResult.PhotoMissing =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          RemovePhotoResult.PhotoMissing.asLeft
        case DeletePhotoResult.RemoveFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          RemovePhotoResult.RemoveFailed(reason).tap(_ => log.error("remove photo", reason)).asLeft
        case DeletePhotoResult.Removed(removed) => removed.asRight

    private def deleteContent(removed: PlantPhoto, key: String): Either[RemovePhotoResult, RemovePhotoResult] =
      contentStore.delete(removed.id) match
        case PhotoWriteResult.Written =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          log.info(s"photo removed ${removed.id.value}")
          RemovePhotoResult.Removed(removed).asRight
        case PhotoWriteResult.WriteFailed(reason) =>
          logJournalFailure("discard photo write intent")(journal.discard(key))
          compensateMetadataRestore(removed, reason).asLeft

    override def getPhotos(plant: PlantId, window: PhotoWindow): GetPhotosResult =
      store.getPhotos(plant, window).tap:
        case GetPhotosResult.ReadFailed(reason) => log.error("get photos", reason)
        case _                                  => ()

    override def getPhotoContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
      contentStore.get(photo, variant).tap:
        case PhotoReadResult.ReadFailed(reason) => log.error("get photo content", reason)
        case _                                  => ()

    private def logJournalFailure(operation: String)(result: PhotoJournalWriteResult): Unit = result match
      case PhotoJournalWriteResult.RecordFailed(reason) => log.error(operation, reason)
      case PhotoJournalWriteResult.IntentMissing        => log.error(s"$operation: photo write intent is missing")
      case PhotoJournalWriteResult.Recorded             => ()

    private def compensateContentDeleteAfterMissingPlant(photoId: PhotoId) =
      contentStore.delete(photoId) match
        case PhotoWriteResult.Written                         => AddPhotoResult.PlantMissing
        case PhotoWriteResult.WriteFailed(compensationReason) =>
          val cause   = RuntimeException("plant missing while adding photo")
          val wrapped = RuntimeException("photo content persisted but metadata write failed and compensation failed", cause)
          wrapped.addSuppressed(compensationReason)
          AddPhotoResult.AddFailed(wrapped).tap(_ => log.error("add photo", wrapped))

    private def compensateContentDeleteAfterAddFailed(photoId: PhotoId, reason: Throwable) =
      contentStore.delete(photoId) match
        case PhotoWriteResult.Written =>
          AddPhotoResult.AddFailed(reason).tap(_ => log.error("add photo", reason))
        case PhotoWriteResult.WriteFailed(compensationReason) =>
          val wrapped = RuntimeException("photo content persisted but metadata write failed and compensation failed", reason)
          wrapped.addSuppressed(compensationReason)
          AddPhotoResult.AddFailed(wrapped).tap(_ => log.error("add photo", wrapped))

    private def compensateMetadataRestore(photo: PlantPhoto, contentDeleteReason: Throwable) =
      store.addPhoto(photo) match
        case _: InsertPhotoResult.Added =>
          RemovePhotoResult.RemoveFailed(contentDeleteReason).tap(_ => log.error("remove photo", contentDeleteReason))
        case InsertPhotoResult.PlantMissing =>
          val compensationCause = RuntimeException("plant missing while restoring photo metadata")
          val wrapped           = RuntimeException("photo metadata removed but content deletion failed and compensation failed", contentDeleteReason)
          wrapped.addSuppressed(compensationCause)
          RemovePhotoResult.RemoveFailed(wrapped).tap(_ => log.error("remove photo", wrapped))
        case InsertPhotoResult.AddFailed(compensationCause) =>
          val wrapped = RuntimeException("photo metadata removed but content deletion failed and compensation failed", contentDeleteReason)
          wrapped.addSuppressed(compensationCause)
          RemovePhotoResult.RemoveFailed(wrapped).tap(_ => log.error("remove photo", wrapped))
