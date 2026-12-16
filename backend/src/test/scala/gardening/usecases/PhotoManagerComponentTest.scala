package gardening.usecases

import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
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
import gardening.ports.PhotoWriteJournal.PhotoJournalListResult
import gardening.ports.PhotoWriteJournal.PhotoJournalWriteResult
import gardening.usecases.PhotoManager.AddPhotoResult
import gardening.usecases.PhotoManager.RemovePhotoResult
import io.github.iltotore.iron.autoRefine
import scodec.bits.ByteVector

import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class PhotoManagerComponentTest extends munit.FunSuite with TestImplicits:

  test("should save the original and thumbnail and complete the upload intent"):
    val plant          = PlantId(buildUuid(1).toString)
    val photoId        = PhotoId(buildUuid(21))
    val captureInstant = Instant.parse("2026-01-01T00:00:05Z")
    val original       = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
    val thumbnail      = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
    val idempotencyKey = "idem-1"
    val expectedPhoto  = PlantPhoto(photoId, plant, captureInstant)
    val contentWrite   = ContentWrite(photo = photoId, original = original, thumbnail = thumbnail)
    val intent         = AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = captureInstant, photo = photoId)
    val refs           = Refs()
    val manager        = buildPhotoManager(
      refs,
      addPhotoResult = InsertPhotoResult.Added(expectedPhoto),
      thumbnailResult = ThumbnailDerivationResult.Derived(thumbnail),
      captureTime = captureInstant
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

    val manager   = buildPhotoManager(refs, intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(doneIntent)))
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

    val listResult = buildPhotoManager(pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.Read(page))).list(plantId, firstPhotoPage)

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

    val addResult = buildPhotoManager(refs, storeContentResult = PhotoWriteResult.WriteFailed(cause)).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when metadata write fails"):
    val cause = RuntimeException("metadata store down")
    val refs  = Refs()

    val addResult = buildPhotoManager(refs, addPhotoResult = InsertPhotoResult.AddFailed(cause)).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.deletedPhotoContentIds.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when plant is missing during metadata write"):
    val refs = Refs()

    val addResult = buildPhotoManager(refs, addPhotoResult = InsertPhotoResult.PlantMissing).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.PlantMissing)
    assertEquals(refs.deletedPhotoContentIds.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.discardedKeys.get(), Vector(idempotencyKey))

  test("should report both failures when metadata write fails and compensation content delete also fails"):
    val primary      = RuntimeException("metadata write failed")
    val compensation = RuntimeException("content delete failed too")

    buildPhotoManager(
      addPhotoResult = InsertPhotoResult.AddFailed(primary),
      deleteContentResult = PhotoWriteResult.WriteFailed(compensation)
    ).add(plantId, photoContent, idempotencyKey) match
      case AddPhotoResult.AddFailed(reason) =>
        val actualSuppressed = reason.getSuppressed.toList
        assertEquals(reason.getCause, primary)
        assertEquals(actualSuppressed, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should report both failures when plant is missing and compensation content delete also fails"):
    val compensation = RuntimeException("content delete failed too")

    buildPhotoManager(
      addPhotoResult = InsertPhotoResult.PlantMissing,
      deleteContentResult = PhotoWriteResult.WriteFailed(compensation)
    ).add(plantId, photoContent, idempotencyKey) match
      case AddPhotoResult.AddFailed(reason) =>
        val actualSuppressed = reason.getSuppressed.toList
        assert(reason.getCause.getMessage.contains("plant missing while adding photo"))
        assertEquals(actualSuppressed, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should fail the upload when a duplicate idempotency key is still in flight"):
    val pendingIntent = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Pending, plantId, date, photo.id)
    val refs          = Refs()

    val manager   = buildPhotoManager(refs, intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(pendingIntent)))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.UploadInProgress)
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should fail the upload when the idempotency key collides with a remove photo write intent"):
    val removeIntent = PhotoWriteIntent.Remove(idempotencyKey, PhotoWriteIntentStatus.Pending, photo.id)
    val refs         = Refs()

    val manager   = buildPhotoManager(refs, intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(removeIntent)))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.KeyConflict)
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should not return another plant's photo when an upload key is reused"):
    val other   = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, PlantId("other"), date, photo.id)
    val manager = buildPhotoManager(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(other)))

    assertEquals(manager.add(plantId, photoContent, idempotencyKey), AddPhotoResult.KeyConflict)

  test("should fail the upload when the journal cannot be read"):
    val cause = RuntimeException("journal unavailable")
    val refs  = Refs()

    val manager   = buildPhotoManager(refs, intents = Map(idempotencyKey -> PhotoJournalFindResult.FindFailed(cause)))
    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should fail the upload without writing content when recording the in-flight write fails"):
    val cause = RuntimeException("journal write failed")
    val refs  = Refs()

    val addResult =
      buildPhotoManager(refs, recordAddResult = PhotoWriteJournal.RecordAddResult.RecordFailed(cause)).add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.storedPhotoContents.get(), Vector.empty)

  test("should still return the added photo when marking the in-flight write done fails"):
    val refs = Refs()

    val addResult =
      buildPhotoManager(refs, markDoneResult = PhotoJournalWriteResult.RecordFailed(RuntimeException("journal down"))).add(
        plantId,
        photoContent,
        idempotencyKey
      )

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(refs.markedDoneKeys.get(), Vector(idempotencyKey))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should keep a completed removal successful when the write intent is missing"):
    val refs = Refs()

    val removeResult = buildPhotoManager(refs, discardResult = PhotoJournalWriteResult.IntentMissing).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should surface PhotoMissing, discard the in-flight record, and not touch the content store"):
    val refs = Refs()

    val removeResult = buildPhotoManager(refs, removePhotoResult = DeletePhotoResult.PhotoMissing).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.PhotoMissing)
    assertEquals(refs.deletedPhotoContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should surface RemoveFailed, discard the in-flight record, and not touch the content store"):
    val cause = RuntimeException("store down")
    val refs  = Refs()

    val removeResult = buildPhotoManager(refs, removePhotoResult = DeletePhotoResult.RemoveFailed(cause)).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.deletedPhotoContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should fail the removal without touching the store when recording the in-flight write fails"):
    val cause = RuntimeException("journal write failed")
    val refs  = Refs()

    val removeResult = buildPhotoManager(refs, recordRemoveResult = PhotoWriteJournal.RecordRemoveResult.RecordFailed(cause)).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.removedPhotoIds.get(), Vector.empty)

  test("should restore metadata and surface the content delete reason when content deletion fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val refs               = Refs()

    val removeResult = buildPhotoManager(refs, deleteContentResult = PhotoWriteResult.WriteFailed(contentDeleteCause)).remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(contentDeleteCause))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.discardedKeys.get(), Vector(photo.id.value.toString))

  test("should report both failures when content deletion fails and metadata restore also fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val compensationCause  = RuntimeException("metadata restore failed")
    val refs               = Refs()

    buildPhotoManager(
      refs,
      deleteContentResult = PhotoWriteResult.WriteFailed(contentDeleteCause),
      addPhotoResult = InsertPhotoResult.AddFailed(compensationCause)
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
      deleteContentResult = PhotoWriteResult.WriteFailed(contentDeleteCause),
      addPhotoResult = InsertPhotoResult.PlantMissing
    ).remove(photo.id) match
      case RemovePhotoResult.RemoveFailed(reason) =>
        val actualSuppressedHead = reason.getSuppressed.head.getMessage
        assertEquals(reason.getCause, contentDeleteCause)
        assert(actualSuppressedHead.contains("plant missing while restoring photo metadata"), actualSuppressedHead)
      case other => fail(s"expected RemoveFailed, got $other")

  test("should surface a photo listing failure from the store"):
    val cause = RuntimeException("store unavailable")

    val listResult = buildPhotoManager(pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.ReadFailed(cause))).list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.ReadFailed(cause))

  test("should surface a photo content read failure"):
    val failure = PhotoReadResult.ReadFailed(RuntimeException("content unavailable"))
    val manager = buildPhotoManager(contents = Map((photo.id -> PhotoVariant.Original) -> failure))
    assertEquals(manager.readContent(photo.id, PhotoVariant.Original), failure)

  test("should not write content if another upload claims the key first"):
    val refs    = Refs()
    val manager = buildPhotoManager(refs, recordAddResult = PhotoWriteJournal.RecordAddResult.KeyExists)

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

  private def buildPhotoManager(
      refs: Refs = Refs(),
      addPhotoResult: InsertPhotoResult = InsertPhotoResult.Added(photo),
      removePhotoResult: DeletePhotoResult = DeletePhotoResult.Removed(photo),
      pages: Map[(PlantId, PhotoWindow), ListPhotosResult] = Map.empty,
      storeContentResult: PhotoWriteResult = PhotoWriteResult.Written,
      deleteContentResult: PhotoWriteResult = PhotoWriteResult.Written,
      contents: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map((photo.id -> PhotoVariant.Original) -> PhotoReadResult.Read(photoContent)),
      thumbnailResult: ThumbnailDerivationResult = ThumbnailDerivationResult.Derived(expectedThumbnail),
      generatedPhotoId: UUID = photoUuid,
      captureTime: Instant = date,
      intents: Map[String, PhotoJournalFindResult] = Map.empty,
      recordAddResult: PhotoWriteJournal.RecordAddResult = PhotoWriteJournal.RecordAddResult.Recorded,
      recordRemoveResult: PhotoWriteJournal.RecordRemoveResult = PhotoWriteJournal.RecordRemoveResult.Recorded(photo.id.value.toString),
      markDoneResult: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discardResult: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  ) =
    val photos = new PhotoStore:
      override def add(photo: PlantPhoto): InsertPhotoResult =
        refs.addedPhotos.updateAndGet(_ :+ photo).pipe(_ => addPhotoResult)
      override def remove(photo: PhotoId): DeletePhotoResult =
        refs.removedPhotoIds.updateAndGet(_ :+ photo).pipe(_ => removePhotoResult)
      override def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
        pages.getOrElse(plant -> window, ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))
    val photoFiles = new PhotoContentStore:
      override def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult =
        val contentWrite = ContentWrite(photo = photo, original = original, thumbnail = thumbnail)
        refs.storedPhotoContents.updateAndGet(_ :+ contentWrite).pipe(_ => storeContentResult)
      override def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        contents.getOrElse(photo -> variant, PhotoReadResult.ContentMissing)
      override def delete(photo: PhotoId): PhotoWriteResult =
        refs.deletedPhotoContentIds.updateAndGet(_ :+ photo).pipe(_ => deleteContentResult)
    val journal = new PhotoWriteJournal:
      override def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
        val addIntentCall = AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = capturedAt, photo = photo)
        refs.recordedAdds.updateAndGet(_ :+ addIntentCall).pipe(_ => recordAddResult)
      override def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult =
        refs.recordedRemoves.updateAndGet(_ :+ photo).pipe(_ => recordRemoveResult)
      override def markDone(key: String): PhotoJournalWriteResult =
        refs.markedDoneKeys.updateAndGet(_ :+ key).pipe(_ => markDoneResult)
      override def discard(key: String): PhotoJournalWriteResult =
        refs.discardedKeys.updateAndGet(_ :+ key).pipe(_ => discardResult)
      override def findByKey(key: String): PhotoJournalFindResult = intents.getOrElse(key, PhotoJournalFindResult.NotFound)
      override def list(): PhotoJournalListResult                 = PhotoJournalListResult.Listed(Vector.empty)
    val thumbnails = new PhotoThumbnailGenerator:
      override def derive(original: PhotoContent): ThumbnailDerivationResult = thumbnailResult
    PhotoManager.make(using photos, photoFiles, journal, thumbnails, () => generatedPhotoId, () => captureTime)
