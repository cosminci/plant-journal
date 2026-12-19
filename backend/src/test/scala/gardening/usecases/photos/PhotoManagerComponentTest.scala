package gardening.usecases.photos

import gardening.capabilities.{Clock, IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.usecases.photos.PhotoContentStore.{PhotoReadResult, PhotoWriteResult}
import gardening.usecases.photos.PhotoManager.{AddPhotoResult, RemovePhotoResult}
import gardening.usecases.photos.PhotoStore.{DeletePhotoResult, InsertPhotoResult, ListPhotosResult}
import gardening.usecases.photos.PhotoThumbnailGenerator.ThumbnailDerivationResult
import gardening.usecases.photos.PhotoWriteJournal.{PhotoJournalFindResult, PhotoJournalListResult, PhotoJournalWriteResult}
import io.github.iltotore.iron.autoRefine
import scodec.bits.ByteVector

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class PhotoManagerComponentTest extends munit.FunSuite with TestImplicits:

  test("should save the original and thumbnail and complete the upload intent"):
    val plant          = PlantId(buildUuid(1).toString)
    val photoUuid      = buildUuid(22)
    val photoId        = PhotoId(photoUuid)
    val captureInstant = Instant.parse("2026-01-01T00:00:05Z")
    val original       = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
    val thumbnail      = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
    val idempotencyKey = "idem-1"
    val expectedPhoto  = PlantPhoto(photoId, plant, captureInstant)
    val contentWrite   = ContentWrite(photo = photoId, original = original, thumbnail = thumbnail)
    val intent         = AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = captureInstant, photo = photoId)
    val photos         = PhotoReplies(add = InsertPhotoResult.Added(expectedPhoto))
    val contents       = ContentReplies(store = PhotoWriteResult.Written)
    val journal        = JournalReplies(
      findByKey = Map(idempotencyKey -> PhotoJournalFindResult.NotFound),
      recordAdd = PhotoWriteJournal.RecordAddResult.Recorded,
      markDone = PhotoJournalWriteResult.Recorded
    )
    val derived = ThumbnailDerivationResult.Derived(thumbnail)
    val refs    = Refs()
    val manager = buildPhotoManager(refs, photos, contents, journal, derived)(using () => photoUuid, () => captureInstant)

    val addResult = manager.add(plant, original, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(expectedPhoto))
    assertEquals(refs.storedContents.get(), Vector(contentWrite))
    assertEquals(refs.addedPhotos.get(), Vector(expectedPhoto))
    assertEquals(refs.recordedAdds.get(), Vector(intent))
    assertEquals(refs.markedDone.get(), Vector(idempotencyKey))
    assertEquals(refs.discarded.get(), Vector.empty)

  private val date              = Instant.parse("2026-01-01T00:00:00Z")
  private val plantId           = PlantId(buildUuid(1).toString)
  private val photoUuid         = buildUuid(21)
  private val photo             = PlantPhoto(PhotoId(photoUuid), plantId, date)
  private val photoContent      = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
  private val expectedThumbnail = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
  private val idempotencyKey    = "idem-1"

  private given IdGenerator = () => photoUuid
  private given Clock       = () => date

  test("should return the existing photo without repeating any writes when retried with a completed idempotency key"):
    val doneIntent = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, plantId, date, photo.id)
    val journal    = JournalReplies(findByKey = Map(idempotencyKey -> PhotoJournalFindResult.Found(doneIntent)))
    val refs       = Refs()
    val manager    = buildPhotoManager(refs, journal = journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(refs.storedContents.get(), Vector.empty)
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.recordedAdds.get(), Vector.empty)
    assertEquals(refs.markedDone.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector.empty)

  private val removalRecorded = PhotoWriteJournal.RecordRemoveResult.Recorded(photo.id.value.toString)

  test("should remove photo metadata and content and discard the removal intent"):
    val photos   = PhotoReplies(remove = DeletePhotoResult.Removed(photo))
    val contents = ContentReplies(delete = PhotoWriteResult.Written)
    val journal  = JournalReplies(recordRemove = removalRecorded)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(refs.removedPhotos.get(), Vector(photo.id))
    assertEquals(refs.deletedContents.get(), Vector(photo.id))
    assertEquals(refs.recordedRemoves.get(), Vector(photo.id))
    assertEquals(refs.discarded.get(), Vector(photo.id.value.toString))

  private val firstPhotoPage = PhotoWindow(offset = 0, size = 3)

  test("should return the photo page with its pagination state"):
    val page    = PhotoPage(Vector(photo), hasNextPage = true)
    val photos  = PhotoReplies(list = Map((plantId -> firstPhotoPage) -> ListPhotosResult.Read(page)))
    val manager = buildPhotoManager(photos = photos)

    val listResult = manager.list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.Read(page))

  test("should return original photo content"):
    val contents = ContentReplies(read = Map((photo.id -> PhotoVariant.Original) -> PhotoReadResult.Read(photoContent)))
    val manager  = buildPhotoManager(contents = contents)

    val contentResult = manager.readContent(photo.id, PhotoVariant.Original)

    assertEquals(contentResult, PhotoReadResult.Read(photoContent))

  test("should report a missing thumbnail"):
    val contents = ContentReplies(read = Map((photo.id -> PhotoVariant.Thumbnail) -> PhotoReadResult.ContentMissing))
    val manager  = buildPhotoManager(contents = contents)

    val contentResult = manager.readContent(photo.id, PhotoVariant.Thumbnail)

    assertEquals(contentResult, PhotoReadResult.ContentMissing)

  test("should surface a photo content read failure"):
    val failure  = PhotoReadResult.ReadFailed(RuntimeException("content unavailable"))
    val contents = ContentReplies(read = Map((photo.id -> PhotoVariant.Original) -> failure))
    val manager  = buildPhotoManager(contents = contents)

    val contentResult = manager.readContent(photo.id, PhotoVariant.Original)

    assertEquals(contentResult, failure)

  private val unclaimedKey = Map(idempotencyKey -> PhotoJournalFindResult.NotFound)

  test("should fail the upload without writing anything when a thumbnail cannot be derived"):
    val reason  = RuntimeException("no image reader available for this content")
    val journal = JournalReplies(findByKey = unclaimedKey)
    val refs    = Refs()
    val manager = buildPhotoManager(refs, journal = journal, thumbnail = ThumbnailDerivationResult.DerivationFailed(reason))

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(reason))
    assertEquals(refs.storedContents.get(), Vector.empty)
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.recordedAdds.get(), Vector.empty)

  private val derivedThumbnail = ThumbnailDerivationResult.Derived(expectedThumbnail)

  test("should surface a content write failure and discard the in-flight record without touching metadata"):
    val cause    = RuntimeException("disk full")
    val contents = ContentReplies(store = PhotoWriteResult.WriteFailed(cause))
    val journal  = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, contents = contents, journal = journal, thumbnail = derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.markedDone.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when metadata write fails"):
    val cause    = RuntimeException("metadata store down")
    val photos   = PhotoReplies(add = InsertPhotoResult.AddFailed(cause))
    val contents = ContentReplies(store = PhotoWriteResult.Written, delete = PhotoWriteResult.Written)
    val journal  = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal, derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(refs.deletedContents.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.markedDone.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when plant is missing during metadata write"):
    val photos   = PhotoReplies(add = InsertPhotoResult.PlantMissing)
    val contents = ContentReplies(store = PhotoWriteResult.Written, delete = PhotoWriteResult.Written)
    val journal  = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal, derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.PlantMissing)
    assertEquals(refs.deletedContents.get(), Vector(PhotoId(photoUuid)))
    assertEquals(refs.discarded.get(), Vector(idempotencyKey))

  test("should report both failures when metadata write fails and compensation content delete also fails"):
    val primary      = RuntimeException("metadata write failed")
    val compensation = RuntimeException("content delete failed too")
    val photos       = PhotoReplies(add = InsertPhotoResult.AddFailed(primary))
    val contents     = ContentReplies(store = PhotoWriteResult.Written, delete = PhotoWriteResult.WriteFailed(compensation))
    val journal      = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded)
    val manager      = buildPhotoManager(photos = photos, contents = contents, journal = journal, thumbnail = derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    addResult match
      case AddPhotoResult.AddFailed(reason) =>
        assertEquals(reason.getCause, primary)
        assertEquals(reason.getSuppressed.toList, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should report both failures when plant is missing and compensation content delete also fails"):
    val compensation = RuntimeException("content delete failed too")
    val photos       = PhotoReplies(add = InsertPhotoResult.PlantMissing)
    val contents     = ContentReplies(store = PhotoWriteResult.Written, delete = PhotoWriteResult.WriteFailed(compensation))
    val journal      = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded)
    val manager      = buildPhotoManager(photos = photos, contents = contents, journal = journal, thumbnail = derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    addResult match
      case AddPhotoResult.AddFailed(reason) =>
        assert(reason.getCause.getMessage.contains("plant missing while adding photo"))
        assertEquals(reason.getSuppressed.toList, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should reject an upload without writing content when its idempotency key is taken"):
    val pendingAdd = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Pending, plantId, date, photo.id)
    val removal    = PhotoWriteIntent.Remove(idempotencyKey, PhotoWriteIntentStatus.Pending, photo.id)
    val otherPlant = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, PlantId("other"), date, photo.id)
    val cases      = List(
      (found = PhotoJournalFindResult.Found(pendingAdd), expected = AddPhotoResult.UploadInProgress),
      (found = PhotoJournalFindResult.Found(removal), expected = AddPhotoResult.KeyConflict),
      (found = PhotoJournalFindResult.Found(otherPlant), expected = AddPhotoResult.KeyConflict)
    )
    cases.foreach: scenario =>
      val journal = JournalReplies(findByKey = Map(idempotencyKey -> scenario.found))
      val refs    = Refs()
      val manager = buildPhotoManager(refs, journal = journal)

      val addResult = manager.add(plantId, photoContent, idempotencyKey)

      assertEquals(addResult, scenario.expected)
      assertEquals(refs.storedContents.get(), Vector.empty)

  test("should not write content if another upload claims the key first"):
    val journal = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.KeyExists)
    val refs    = Refs()
    val manager = buildPhotoManager(refs, journal = journal, thumbnail = derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.KeyConflict)
    assertEquals(refs.storedContents.get(), Vector.empty)

  test("should fail the upload without writing content when the journal cannot be read or written"):
    val cause = RuntimeException("journal unavailable")
    val cases = List(
      JournalReplies(findByKey = Map(idempotencyKey -> PhotoJournalFindResult.FindFailed(cause))),
      JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.RecordFailed(cause))
    )
    cases.foreach: journal =>
      val refs    = Refs()
      val manager = buildPhotoManager(refs, journal = journal, thumbnail = derivedThumbnail)

      val addResult = manager.add(plantId, photoContent, idempotencyKey)

      assertEquals(addResult, AddPhotoResult.AddFailed(cause))
      assertEquals(refs.storedContents.get(), Vector.empty)

  test("should still return the added photo when marking the in-flight write done fails"):
    val photos   = PhotoReplies(add = InsertPhotoResult.Added(photo))
    val contents = ContentReplies(store = PhotoWriteResult.Written)
    val failure  = PhotoJournalWriteResult.RecordFailed(RuntimeException("journal down"))
    val journal  = JournalReplies(findByKey = unclaimedKey, recordAdd = PhotoWriteJournal.RecordAddResult.Recorded, markDone = failure)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal, derivedThumbnail)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(refs.markedDone.get(), Vector(idempotencyKey))
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should keep a completed removal successful when the write intent is missing"):
    val photos   = PhotoReplies(remove = DeletePhotoResult.Removed(photo))
    val contents = ContentReplies(delete = PhotoWriteResult.Written)
    val journal  = JournalReplies(recordRemove = removalRecorded, discard = PhotoJournalWriteResult.IntentMissing)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(refs.discarded.get(), Vector(photo.id.value.toString))

  test("should surface a failed metadata removal, discard the in-flight record, and not touch the content store"):
    val cause = RuntimeException("store down")
    val cases = List(
      (remove = DeletePhotoResult.PhotoMissing, expected = RemovePhotoResult.PhotoMissing),
      (remove = DeletePhotoResult.RemoveFailed(cause), expected = RemovePhotoResult.RemoveFailed(cause))
    )
    cases.foreach: scenario =>
      val photos  = PhotoReplies(remove = scenario.remove)
      val journal = JournalReplies(recordRemove = removalRecorded)
      val refs    = Refs()
      val manager = buildPhotoManager(refs, photos, journal = journal)

      val removeResult = manager.remove(photo.id)

      assertEquals(removeResult, scenario.expected)
      assertEquals(refs.deletedContents.get(), Vector.empty)
      assertEquals(refs.discarded.get(), Vector(photo.id.value.toString))

  test("should fail the removal without touching the store when recording the in-flight write fails"):
    val cause   = RuntimeException("journal write failed")
    val journal = JournalReplies(recordRemove = PhotoWriteJournal.RecordRemoveResult.RecordFailed(cause))
    val refs    = Refs()
    val manager = buildPhotoManager(refs, journal = journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.removedPhotos.get(), Vector.empty)

  test("should restore metadata and surface the content delete reason when content deletion fails"):
    val cause    = RuntimeException("content store down")
    val photos   = PhotoReplies(remove = DeletePhotoResult.Removed(photo), add = InsertPhotoResult.Added(photo))
    val contents = ContentReplies(delete = PhotoWriteResult.WriteFailed(cause))
    val journal  = JournalReplies(recordRemove = removalRecorded)
    val refs     = Refs()
    val manager  = buildPhotoManager(refs, photos, contents, journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.discarded.get(), Vector(photo.id.value.toString))

  test("should report both failures when content deletion fails and metadata restore also fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val compensationCause  = RuntimeException("metadata restore failed")
    val photos             = PhotoReplies(add = InsertPhotoResult.AddFailed(compensationCause), remove = DeletePhotoResult.Removed(photo))
    val contents           = ContentReplies(delete = PhotoWriteResult.WriteFailed(contentDeleteCause))
    val journal            = JournalReplies(recordRemove = removalRecorded)
    val manager            = buildPhotoManager(photos = photos, contents = contents, journal = journal)

    val removeResult = manager.remove(photo.id)

    removeResult match
      case RemovePhotoResult.RemoveFailed(reason) =>
        assertEquals(reason.getCause, contentDeleteCause)
        assertEquals(reason.getSuppressed.toList, List(compensationCause))
      case other => fail(s"expected RemoveFailed, got $other")

  test("should report both failures when content deletion fails and plant is missing during metadata restore"):
    val contentDeleteCause = RuntimeException("content store down")
    val photos             = PhotoReplies(add = InsertPhotoResult.PlantMissing, remove = DeletePhotoResult.Removed(photo))
    val contents           = ContentReplies(delete = PhotoWriteResult.WriteFailed(contentDeleteCause))
    val journal            = JournalReplies(recordRemove = removalRecorded)
    val manager            = buildPhotoManager(photos = photos, contents = contents, journal = journal)

    val removeResult = manager.remove(photo.id)

    removeResult match
      case RemovePhotoResult.RemoveFailed(reason) =>
        val suppressed = reason.getSuppressed.head.getMessage
        assertEquals(reason.getCause, contentDeleteCause)
        assert(suppressed.contains("plant missing while restoring photo metadata"), suppressed)
      case other => fail(s"expected RemoveFailed, got $other")

  test("should surface a photo listing failure from the store"):
    val cause   = RuntimeException("store unavailable")
    val photos  = PhotoReplies(list = Map((plantId -> firstPhotoPage) -> ListPhotosResult.ReadFailed(cause)))
    val manager = buildPhotoManager(photos = photos)

    val listResult = manager.list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.ReadFailed(cause))

  private case class ContentWrite(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent)
  private case class AddIntentCall(key: String, plant: PlantId, capturedAt: Instant, photo: PhotoId)

  final private case class Refs():
    val addedPhotos     = AtomicReference(Vector.empty[PlantPhoto])
    val removedPhotos   = AtomicReference(Vector.empty[PhotoId])
    val storedContents  = AtomicReference(Vector.empty[ContentWrite])
    val deletedContents = AtomicReference(Vector.empty[PhotoId])
    val recordedAdds    = AtomicReference(Vector.empty[AddIntentCall])
    val recordedRemoves = AtomicReference(Vector.empty[PhotoId])
    val markedDone      = AtomicReference(Vector.empty[String])
    val discarded       = AtomicReference(Vector.empty[String])

  final private case class PhotoReplies(
      add: InsertPhotoResult = InsertPhotoResult.Added(photo),
      remove: DeletePhotoResult = DeletePhotoResult.Removed(photo),
      list: Map[(PlantId, PhotoWindow), ListPhotosResult] = Map.empty
  )

  final private case class ContentReplies(
      read: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map.empty,
      store: PhotoWriteResult = PhotoWriteResult.Written,
      delete: PhotoWriteResult = PhotoWriteResult.Written
  )

  final private case class JournalReplies(
      findByKey: Map[String, PhotoJournalFindResult] = Map.empty,
      recordAdd: PhotoWriteJournal.RecordAddResult = PhotoWriteJournal.RecordAddResult.Recorded,
      recordRemove: PhotoWriteJournal.RecordRemoveResult = PhotoWriteJournal.RecordRemoveResult.Recorded(photo.id.value.toString),
      markDone: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discard: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  )

  private def buildPhotoManager(
      refs: Refs = Refs(),
      photos: PhotoReplies = PhotoReplies(),
      contents: ContentReplies = ContentReplies(),
      journal: JournalReplies = JournalReplies(),
      thumbnail: ThumbnailDerivationResult = ThumbnailDerivationResult.Derived(expectedThumbnail)
  )(using ids: IdGenerator, clock: Clock) =
    val photoStore = new PhotoStore:
      def add(photo: PlantPhoto): InsertPhotoResult                   = refs.addedPhotos.updateAndGet(_ :+ photo).pipe(_ => photos.add)
      def remove(photo: PhotoId): DeletePhotoResult                   = refs.removedPhotos.updateAndGet(_ :+ photo).pipe(_ => photos.remove)
      def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
        photos.list.getOrElse(plant -> window, fail(s"unexpected listing of $window for $plant"))
    val contentStore = new PhotoContentStore:
      def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult =
        refs.storedContents.updateAndGet(_ :+ ContentWrite(photo = photo, original = original, thumbnail = thumbnail)).pipe(_ => contents.store)
      def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        contents.read.getOrElse(photo -> variant, fail(s"unexpected read of $variant for $photo"))
      def delete(photo: PhotoId): PhotoWriteResult = refs.deletedContents.updateAndGet(_ :+ photo).pipe(_ => contents.delete)
    val writeJournal = new PhotoWriteJournal:
      def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
        refs.recordedAdds
          .updateAndGet(_ :+ AddIntentCall(key = idempotencyKey, plant = plant, capturedAt = capturedAt, photo = photo))
          .pipe(_ => journal.recordAdd)
      def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult =
        refs.recordedRemoves.updateAndGet(_ :+ photo).pipe(_ => journal.recordRemove)
      def markDone(key: String): PhotoJournalWriteResult = refs.markedDone.updateAndGet(_ :+ key).pipe(_ => journal.markDone)
      def discard(key: String): PhotoJournalWriteResult  = refs.discarded.updateAndGet(_ :+ key).pipe(_ => journal.discard)
      def findByKey(key: String): PhotoJournalFindResult = journal.findByKey.getOrElse(key, fail(s"unexpected lookup of $key"))
      def list(): PhotoJournalListResult                 = PhotoJournalListResult.Listed(Vector.empty)
    val thumbnails: PhotoThumbnailGenerator = _ => thumbnail
    PhotoManager.make(using photoStore, contentStore, writeJournal, thumbnails, ids, clock)
