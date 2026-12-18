package gardening.usecases

import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.ports.*
import gardening.ports.PhotoContentStore.{PhotoReadResult, PhotoWriteResult}
import gardening.ports.PhotoStore.{DeletePhotoResult, InsertPhotoResult, ListPhotosResult}
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import gardening.ports.PhotoWriteJournal.{PhotoJournalFindResult, PhotoJournalListResult, PhotoJournalWriteResult}
import gardening.usecases.PhotoManager.{AddPhotoResult, RemovePhotoResult}
import io.github.iltotore.iron.autoRefine
import scodec.bits.ByteVector

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class PhotoManagerComponentTest extends munit.FunSuite with TestImplicits:

  test("should save the original and thumbnail and complete the upload intent"):
    val plant          = PlantId(buildUuid(1).toString)
    val photoId        = PhotoId(buildUuid(21))
    val original       = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
    val thumbnail      = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
    val idempotencyKey = "idem-1"
    val expectedPhoto  = PlantPhoto(photoId, plant, date)
    val contentWrite   = ContentWrite(photo = photoId, original = original, thumbnail = thumbnail)
    val intent         = AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = date, photo = photoId)
    val refs           = Refs()
    val manager        = buildPhotoManager(
      refs,
      photos = PhotoStoreReplies(add = InsertPhotoResult.Added(expectedPhoto)),
      thumbnailResult = ThumbnailDerivationResult.Derived(thumbnail)
    )

    val addResult = manager.add(plant, original, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(expectedPhoto))
    assertEquals(refs.storedPhotoContents.get(), Vector(contentWrite))
    assertEquals(refs.addedPhotos.get(), Vector(expectedPhoto))
    assertEquals(refs.recordedAdds.get(), Vector(intent))
    assertEquals(refs.markedDoneKeys.get(), Vector(idempotencyKey))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  private val date              = Instant.parse("2026-01-01T00:00:00Z")
  private val plantId           = PlantId(buildUuid(1).toString)
  private val photoUuid         = buildUuid(21)
  private val photo             = PlantPhoto(PhotoId(photoUuid), plantId, date)
  private val photoContent      = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
  private val expectedThumbnail = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
  private val firstPhotoPage    = PhotoWindow(offset = 0, size = 3)
  private val idempotencyKey    = "idem-1"

  test("should return the existing photo without repeating any writes when retried with a completed idempotency key"):
    val doneIntent = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, plantId, date, photo.id)
    val refs       = Refs()

    val manager   = buildPhotoManager(refs, journal = JournalReplies(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(doneIntent))))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.recordedAdds.get(), Vector.empty)
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should remove photo metadata and content and discard the removal intent"):
    val refs = Refs()

    val removeResult = buildPhotoManager(refs).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(refs.removedPhotoIds.get(), Vector(photo.id))
    assertEquals(refs.deletedPhotoContentIds.get(), Vector(photo.id))
    assertEquals(refs.recordedRemoves.get(), Vector(photo.id))
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should return the photo page with its pagination state"):
    val page = PhotoPage(Vector(photo), hasNextPage = true)

    val photos = PhotoStoreReplies(
      pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.Read(page))
    )
    val listResult = buildPhotoManager(photos = photos).list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.Read(page))

  test("should return original photo content"):
    val contentResult = buildPhotoManager().readContent(photo.id, PhotoVariant.Original)

    assertEquals(contentResult, PhotoReadResult.Read(photoContent))

  test("should report a missing thumbnail"):
    val manager = buildPhotoManager()

    val contentResult = manager.readContent(photo.id, PhotoVariant.Thumbnail)

    assertEquals(contentResult, PhotoReadResult.ContentMissing)

  test("should fail the upload without writing anything when a thumbnail cannot be derived"):
    val reason = RuntimeException("no image reader available for this content")
    val refs   = Refs()

    val addResult =
      buildPhotoManager(refs, thumbnailResult = ThumbnailDerivationResult.DerivationFailed(reason)).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(reason))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.recordedAdds.get(), Vector.empty)

  test("should surface a content write failure and discard the in-flight record without touching metadata"):
    val cause = RuntimeException("disk full")
    val refs  = Refs()

    val addResult = buildPhotoManager(
      refs,
      photoFiles = PhotoContentReplies(store = PhotoWriteResult.WriteFailed(cause))
    ).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when metadata write fails"):
    val cause = RuntimeException("metadata store down")
    val refs  = Refs()

    val addResult =
      buildPhotoManager(refs, photos = PhotoStoreReplies(add = InsertPhotoResult.AddFailed(cause))).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.deletedPhotoContentIds.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when plant is missing during metadata write"):
    val refs = Refs()

    val addResult =
      buildPhotoManager(refs, photos = PhotoStoreReplies(add = InsertPhotoResult.PlantMissing)).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.PlantMissing)
    assertEquals(refs.deletedPhotoContentIds.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should report both failures when metadata write fails and compensation content delete also fails"):
    val primary      = RuntimeException("metadata write failed")
    val compensation = RuntimeException("content delete failed too")

    buildPhotoManager(
      photos = PhotoStoreReplies(add = InsertPhotoResult.AddFailed(primary)),
      photoFiles = PhotoContentReplies(delete = PhotoWriteResult.WriteFailed(compensation))
    ).add(plantId, photoContent, idempotencyKey) match
      case AddPhotoResult.AddFailed(reason) =>
        val actualSuppressed = reason.getSuppressed.toList
        assertEquals(reason.getCause, primary)
        assertEquals(actualSuppressed, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should report both failures when plant is missing and compensation content delete also fails"):
    val compensation = RuntimeException("content delete failed too")

    buildPhotoManager(
      photos = PhotoStoreReplies(add = InsertPhotoResult.PlantMissing),
      photoFiles = PhotoContentReplies(delete = PhotoWriteResult.WriteFailed(compensation))
    ).add(plantId, photoContent, idempotencyKey) match
      case AddPhotoResult.AddFailed(reason) =>
        val actualSuppressed = reason.getSuppressed.toList
        assert(reason.getCause.getMessage.contains("plant missing while adding photo"))
        assertEquals(actualSuppressed, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should fail the upload when a duplicate idempotency key is still in flight"):
    val pendingIntent = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Pending, plantId, date, photo.id)
    val refs          = Refs()

    val manager   = buildPhotoManager(refs, journal = JournalReplies(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(pendingIntent))))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.UploadInProgress)
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should fail the upload when the idempotency key collides with a remove photo write intent"):
    val removeIntent = PhotoWriteIntent.Remove(idempotencyKey, PhotoWriteIntentStatus.Pending, photo.id)
    val refs         = Refs()

    val manager   = buildPhotoManager(refs, journal = JournalReplies(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(removeIntent))))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.KeyConflict)
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should not return another plant's photo when an upload key is reused"):
    val other   = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, PlantId("other"), date, photo.id)
    val manager = buildPhotoManager(journal = JournalReplies(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(other))))

    assertEquals(manager.add(plantId, photoContent, idempotencyKey), AddPhotoResult.KeyConflict)

  test("should fail the upload when the journal cannot be read"):
    val cause = RuntimeException("journal unavailable")
    val refs  = Refs()

    val manager   = buildPhotoManager(refs, journal = JournalReplies(intents = Map(idempotencyKey -> PhotoJournalFindResult.FindFailed(cause))))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should fail the upload without writing content when recording the in-flight write fails"):
    val cause = RuntimeException("journal write failed")
    val refs  = Refs()

    val addResult =
      buildPhotoManager(
        refs,
        journal = JournalReplies(recordAdd = PhotoWriteJournal.RecordAddResult.RecordFailed(cause))
      ).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should still return the added photo when marking the in-flight write done fails"):
    val refs = Refs()

    val addResult =
      buildPhotoManager(refs, journal = JournalReplies(markDone = PhotoJournalWriteResult.RecordFailed(RuntimeException("journal down")))).add(
        plantId,
        photoContent,
        idempotencyKey
      )

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(refs.markedDoneKeys.get(), Vector(idempotencyKey))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should keep a completed removal successful when the write intent is missing"):
    val refs = Refs()

    val removeResult = buildPhotoManager(refs, journal = JournalReplies(discard = PhotoJournalWriteResult.IntentMissing)).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should surface PhotoMissing, discard the in-flight record, and not touch the content store"):
    val refs = Refs()

    val removeResult = buildPhotoManager(refs, photos = PhotoStoreReplies(remove = DeletePhotoResult.PhotoMissing)).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.PhotoMissing)
    assertEquals(refs.deletedPhotoContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should surface RemoveFailed, discard the in-flight record, and not touch the content store"):
    val cause = RuntimeException("store down")
    val refs  = Refs()

    val removeResult = buildPhotoManager(refs, photos = PhotoStoreReplies(remove = DeletePhotoResult.RemoveFailed(cause))).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.deletedPhotoContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should fail the removal without touching the store when recording the in-flight write fails"):
    val cause = RuntimeException("journal write failed")
    val refs  = Refs()

    val removeResult =
      buildPhotoManager(refs, journal = JournalReplies(recordRemove = PhotoWriteJournal.RecordRemoveResult.RecordFailed(cause))).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.removedPhotoIds.get(), Vector.empty)

  test("should restore metadata and surface the content delete reason when content deletion fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val refs               = Refs()

    val removeResult =
      buildPhotoManager(refs, photoFiles = PhotoContentReplies(delete = PhotoWriteResult.WriteFailed(contentDeleteCause))).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(contentDeleteCause))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should report both failures when content deletion fails and metadata restore also fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val compensationCause  = RuntimeException("metadata restore failed")
    val refs               = Refs()

    buildPhotoManager(
      refs,
      photos = PhotoStoreReplies(add = InsertPhotoResult.AddFailed(compensationCause)),
      photoFiles = PhotoContentReplies(delete = PhotoWriteResult.WriteFailed(contentDeleteCause))
    ).remove(photo.id) match
      case RemovePhotoResult.RemoveFailed(reason) =>
        val actualSuppressed = reason.getSuppressed.toList
        assertEquals(reason.getCause, contentDeleteCause)
        assertEquals(actualSuppressed, List(compensationCause))
      case other => fail(s"expected RemoveFailed, got $other")

  test("should report both failures when content deletion fails and plant is missing during metadata restore"):
    val contentDeleteCause = RuntimeException("content store down")
    val refs               = Refs()

    buildPhotoManager(
      refs,
      photos = PhotoStoreReplies(add = InsertPhotoResult.PlantMissing),
      photoFiles = PhotoContentReplies(delete = PhotoWriteResult.WriteFailed(contentDeleteCause))
    ).remove(photo.id) match
      case RemovePhotoResult.RemoveFailed(reason) =>
        val actualSuppressedHead = reason.getSuppressed.head.getMessage
        assertEquals(reason.getCause, contentDeleteCause)
        assert(actualSuppressedHead.contains("plant missing while restoring photo metadata"), actualSuppressedHead)
      case other => fail(s"expected RemoveFailed, got $other")

  test("should surface a photo listing failure from the store"):
    val cause = RuntimeException("store unavailable")

    val photos = PhotoStoreReplies(
      pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.ReadFailed(cause))
    )
    val listResult = buildPhotoManager(photos = photos).list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.ReadFailed(cause))

  test("should surface a photo content read failure"):
    val failure = PhotoReadResult.ReadFailed(RuntimeException("content unavailable"))
    val manager = buildPhotoManager(photoFiles = PhotoContentReplies(contents = Map((photo.id -> PhotoVariant.Original) -> failure)))
    assertEquals(manager.readContent(photo.id, PhotoVariant.Original), failure)

  test("should not write content if another upload claims the key first"):
    val refs    = Refs()
    val manager = buildPhotoManager(refs, journal = JournalReplies(recordAdd = PhotoWriteJournal.RecordAddResult.KeyExists))

    assertEquals(manager.add(plantId, photoContent, idempotencyKey), AddPhotoResult.KeyConflict)
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  private case class ContentWrite(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent)
  private case class AddIntentCall(key: String, plant: PlantId, capturedAt: Instant, photo: PhotoId)
  final private case class Refs():
    val addedPhotos: AtomicReference[Vector[PlantPhoto]]           = AtomicReference(Vector.empty)
    val removedPhotoIds: AtomicReference[Vector[PhotoId]]          = AtomicReference(Vector.empty)
    val storedPhotoContents: AtomicReference[Vector[ContentWrite]] = AtomicReference(Vector.empty)
    val deletedPhotoContentIds: AtomicReference[Vector[PhotoId]]   = AtomicReference(Vector.empty)
    val recordedAdds: AtomicReference[Vector[AddIntentCall]]       = AtomicReference(Vector.empty)
    val recordedRemoves: AtomicReference[Vector[PhotoId]]          = AtomicReference(Vector.empty)
    val markedDoneKeys: AtomicReference[Vector[String]]            = AtomicReference(Vector.empty)
    val discardedKeys: AtomicReference[Vector[String]]             = AtomicReference(Vector.empty)

  final private case class PhotoStoreReplies(
      add: InsertPhotoResult = InsertPhotoResult.Added(photo),
      remove: DeletePhotoResult = DeletePhotoResult.Removed(photo),
      pages: Map[(PlantId, PhotoWindow), ListPhotosResult] = Map.empty
  )

  final private case class PhotoContentReplies(
      store: PhotoWriteResult = PhotoWriteResult.Written,
      delete: PhotoWriteResult = PhotoWriteResult.Written,
      contents: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map((photo.id -> PhotoVariant.Original) -> PhotoReadResult.Read(photoContent))
  )

  final private case class JournalReplies(
      intents: Map[String, PhotoJournalFindResult] = Map.empty,
      recordAdd: PhotoWriteJournal.RecordAddResult = PhotoWriteJournal.RecordAddResult.Recorded,
      recordRemove: PhotoWriteJournal.RecordRemoveResult = PhotoWriteJournal.RecordRemoveResult.Recorded(photo.id.value.toString),
      markDone: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discard: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  )

  private def buildPhotoManager(
      refs: Refs = Refs(),
      photos: PhotoStoreReplies = PhotoStoreReplies(),
      photoFiles: PhotoContentReplies = PhotoContentReplies(),
      journal: JournalReplies = JournalReplies(),
      thumbnailResult: ThumbnailDerivationResult = ThumbnailDerivationResult.Derived(expectedThumbnail)
  ) =
    val photoStore = new PhotoStore:
      override def add(photo: PlantPhoto): InsertPhotoResult =
        refs.addedPhotos.updateAndGet(_ :+ photo).pipe(_ => photos.add)
      override def remove(photo: PhotoId): DeletePhotoResult =
        refs.removedPhotoIds.updateAndGet(_ :+ photo).pipe(_ => photos.remove)
      override def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
        photos.pages.getOrElse(plant -> window, ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))
    val contentStore = new PhotoContentStore:
      override def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult =
        val contentWrite = ContentWrite(photo = photo, original = original, thumbnail = thumbnail)
        refs.storedPhotoContents.updateAndGet(_ :+ contentWrite).pipe(_ => photoFiles.store)
      override def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        photoFiles.contents.getOrElse(photo -> variant, PhotoReadResult.ContentMissing)
      override def delete(photo: PhotoId): PhotoWriteResult =
        refs.deletedPhotoContentIds.updateAndGet(_ :+ photo).pipe(_ => photoFiles.delete)
    val writeJournal = new PhotoWriteJournal:
      override def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
        val addIntentCall = AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = capturedAt, photo = photo)
        refs.recordedAdds.updateAndGet(_ :+ addIntentCall).pipe(_ => journal.recordAdd)
      override def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult =
        refs.recordedRemoves.updateAndGet(_ :+ photo).pipe(_ => journal.recordRemove)
      override def markDone(key: String): PhotoJournalWriteResult =
        refs.markedDoneKeys.updateAndGet(_ :+ key).pipe(_ => journal.markDone)
      override def discard(key: String): PhotoJournalWriteResult =
        refs.discardedKeys.updateAndGet(_ :+ key).pipe(_ => journal.discard)
      override def findByKey(key: String): PhotoJournalFindResult = journal.intents.getOrElse(key, PhotoJournalFindResult.NotFound)
      override def list(): PhotoJournalListResult                 = PhotoJournalListResult.Listed(Vector.empty)
    val thumbnails = new PhotoThumbnailGenerator:
      override def derive(original: PhotoContent): ThumbnailDerivationResult = thumbnailResult
    PhotoManager.make(using photoStore, contentStore, writeJournal, thumbnails, () => photoUuid, () => date)
