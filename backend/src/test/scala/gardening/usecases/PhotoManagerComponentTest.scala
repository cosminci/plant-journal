package gardening.usecases

import gardening.capabilities.{Clock, IdGenerator, TestImplicits}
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
    val photoUuid      = buildUuid(22)
    val photoId        = PhotoId(photoUuid)
    val captureInstant = Instant.parse("2026-01-01T00:00:05Z")
    val original       = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
    val thumbnail      = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
    val idempotencyKey = "idem-1"
    val expectedPhoto  = PlantPhoto(photoId, plant, captureInstant)
    val contentWrite   = ContentWrite(photo = photoId, original = original, thumbnail = thumbnail)
    val intent         = AddIntent(key = idempotencyKey, plant = plant, capturedAt = captureInstant, photo = photoId)
    val photos         = ScriptedPhotoStore(addition = InsertPhotoResult.Added(expectedPhoto))
    val contents       = ScriptedPhotoContentStore()
    val journal        = ScriptedPhotoWriteJournal()
    val manager        =
      buildPhotoManager(photos, contents, journal, ThumbnailDerivationResult.Derived(thumbnail))(using () => photoUuid, () => captureInstant)

    val addResult = manager.add(plant, original, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(expectedPhoto))
    assertEquals(contents.saved.get(), Vector(contentWrite))
    assertEquals(photos.added.get(), Vector(expectedPhoto))
    assertEquals(journal.recordedAdds.get(), Vector(intent))
    assertEquals(journal.completed.get(), Vector(idempotencyKey))
    assertEquals(journal.discarded.get(), Vector.empty)

  private val date              = Instant.parse("2026-01-01T00:00:00Z")
  private val plantId           = PlantId(buildUuid(1).toString)
  private val photoUuid         = buildUuid(21)
  private val photo             = PlantPhoto(PhotoId(photoUuid), plantId, date)
  private val photoContent      = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
  private val expectedThumbnail = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
  private val firstPhotoPage    = PhotoWindow(offset = 0, size = 3)
  private val idempotencyKey    = "idem-1"

  private given IdGenerator = () => photoUuid
  private given Clock       = () => date

  test("should return the existing photo without repeating any writes when retried with a completed idempotency key"):
    val doneIntent = PhotoWriteIntent.Add(idempotencyKey, PhotoWriteIntentStatus.Done, plantId, date, photo.id)
    val photos     = ScriptedPhotoStore()
    val contents   = ScriptedPhotoContentStore()
    val journal    = ScriptedPhotoWriteJournal(intents = Map(idempotencyKey -> PhotoJournalFindResult.Found(doneIntent)))
    val manager    = buildPhotoManager(photos, contents, journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(contents.saved.get(), Vector.empty)
    assertEquals(photos.added.get(), Vector.empty)
    assertEquals(journal.recordedAdds.get(), Vector.empty)
    assertEquals(journal.completed.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should remove photo metadata and content and discard the removal intent"):
    val photos   = ScriptedPhotoStore()
    val contents = ScriptedPhotoContentStore()
    val journal  = ScriptedPhotoWriteJournal()
    val manager  = buildPhotoManager(photos, contents, journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(photos.removed.get(), Vector(photo.id))
    assertEquals(contents.deleted.get(), Vector(photo.id))
    assertEquals(journal.recordedRemoves.get(), Vector(photo.id))
    assertEquals(journal.discarded.get(), Vector(photo.id.value.toString))

  test("should return the photo page with its pagination state"):
    val page    = PhotoPage(Vector(photo), hasNextPage = true)
    val photos  = ScriptedPhotoStore(pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.Read(page)))
    val manager = buildPhotoManager(photos)

    val listResult = manager.list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.Read(page))

  test("should return original photo content"):
    val contentResult = buildPhotoManager().readContent(photo.id, PhotoVariant.Original)

    assertEquals(contentResult, PhotoReadResult.Read(photoContent))

  test("should report a missing thumbnail"):
    val contentResult = buildPhotoManager().readContent(photo.id, PhotoVariant.Thumbnail)

    assertEquals(contentResult, PhotoReadResult.ContentMissing)

  test("should surface a photo content read failure"):
    val failure  = PhotoReadResult.ReadFailed(RuntimeException("content unavailable"))
    val contents = ScriptedPhotoContentStore(stored = Map((photo.id -> PhotoVariant.Original) -> failure))
    val manager  = buildPhotoManager(contents = contents)

    assertEquals(manager.readContent(photo.id, PhotoVariant.Original), failure)

  test("should fail the upload without writing anything when a thumbnail cannot be derived"):
    val reason   = RuntimeException("no image reader available for this content")
    val photos   = ScriptedPhotoStore()
    val contents = ScriptedPhotoContentStore()
    val journal  = ScriptedPhotoWriteJournal()
    val manager  = buildPhotoManager(photos, contents, journal, ThumbnailDerivationResult.DerivationFailed(reason))

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(reason))
    assertEquals(contents.saved.get(), Vector.empty)
    assertEquals(photos.added.get(), Vector.empty)
    assertEquals(journal.recordedAdds.get(), Vector.empty)

  test("should surface a content write failure and discard the in-flight record without touching metadata"):
    val cause    = RuntimeException("disk full")
    val photos   = ScriptedPhotoStore()
    val contents = ScriptedPhotoContentStore(saving = PhotoWriteResult.WriteFailed(cause))
    val journal  = ScriptedPhotoWriteJournal()
    val manager  = buildPhotoManager(photos, contents, journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(photos.added.get(), Vector.empty)
    assertEquals(journal.completed.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when metadata write fails"):
    val cause    = RuntimeException("metadata store down")
    val contents = ScriptedPhotoContentStore()
    val journal  = ScriptedPhotoWriteJournal()
    val manager  = buildPhotoManager(ScriptedPhotoStore(addition = InsertPhotoResult.AddFailed(cause)), contents, journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.AddFailed(cause))
    assertEquals(contents.deleted.get(), Vector(PhotoId(photoUuid)))
    assertEquals(journal.completed.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector(idempotencyKey))

  test("should compensate by deleting content and discarding the in-flight record when plant is missing during metadata write"):
    val contents = ScriptedPhotoContentStore()
    val journal  = ScriptedPhotoWriteJournal()
    val manager  = buildPhotoManager(ScriptedPhotoStore(addition = InsertPhotoResult.PlantMissing), contents, journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.PlantMissing)
    assertEquals(contents.deleted.get(), Vector(PhotoId(photoUuid)))
    assertEquals(journal.discarded.get(), Vector(idempotencyKey))

  test("should report both failures when metadata write fails and compensation content delete also fails"):
    val primary      = RuntimeException("metadata write failed")
    val compensation = RuntimeException("content delete failed too")
    val photos       = ScriptedPhotoStore(addition = InsertPhotoResult.AddFailed(primary))
    val contents     = ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(compensation))

    buildPhotoManager(photos, contents).add(plantId, photoContent, idempotencyKey) match
      case AddPhotoResult.AddFailed(reason) =>
        assertEquals(reason.getCause, primary)
        assertEquals(reason.getSuppressed.toList, List(compensation))
      case other => fail(s"expected AddFailed, got $other")

  test("should report both failures when plant is missing and compensation content delete also fails"):
    val compensation = RuntimeException("content delete failed too")
    val photos       = ScriptedPhotoStore(addition = InsertPhotoResult.PlantMissing)
    val contents     = ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(compensation))

    buildPhotoManager(photos, contents).add(plantId, photoContent, idempotencyKey) match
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
      val contents = ScriptedPhotoContentStore()
      val journal  = ScriptedPhotoWriteJournal(intents = Map(idempotencyKey -> scenario.found))
      val manager  = buildPhotoManager(contents = contents, journal = journal)

      val addResult = manager.add(plantId, photoContent, idempotencyKey)

      assertEquals(addResult, scenario.expected)
      assertEquals(contents.saved.get(), Vector.empty)

  test("should not write content if another upload claims the key first"):
    val contents = ScriptedPhotoContentStore()
    val journal  = ScriptedPhotoWriteJournal(addRecording = PhotoWriteJournal.RecordAddResult.KeyExists)
    val manager  = buildPhotoManager(contents = contents, journal = journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.KeyConflict)
    assertEquals(contents.saved.get(), Vector.empty)

  test("should fail the upload without writing content when the journal cannot be read or written"):
    val cause = RuntimeException("journal unavailable")
    val cases = List(
      ScriptedPhotoWriteJournal(intents = Map(idempotencyKey -> PhotoJournalFindResult.FindFailed(cause))),
      ScriptedPhotoWriteJournal(addRecording = PhotoWriteJournal.RecordAddResult.RecordFailed(cause))
    )
    cases.foreach: journal =>
      val contents = ScriptedPhotoContentStore()
      val manager  = buildPhotoManager(contents = contents, journal = journal)

      val addResult = manager.add(plantId, photoContent, idempotencyKey)

      assertEquals(addResult, AddPhotoResult.AddFailed(cause))
      assertEquals(contents.saved.get(), Vector.empty)

  test("should still return the added photo when marking the in-flight write done fails"):
    val journal = ScriptedPhotoWriteJournal(completion = PhotoJournalWriteResult.RecordFailed(RuntimeException("journal down")))
    val manager = buildPhotoManager(journal = journal)

    val addResult = manager.add(plantId, photoContent, idempotencyKey)

    assertEquals(addResult, AddPhotoResult.Added(photo))
    assertEquals(journal.completed.get(), Vector(idempotencyKey))
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should keep a completed removal successful when the write intent is missing"):
    val journal = ScriptedPhotoWriteJournal(discarding = PhotoJournalWriteResult.IntentMissing)
    val manager = buildPhotoManager(journal = journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.Removed(photo))
    assertEquals(journal.discarded.get(), Vector(photo.id.value.toString))

  test("should surface a failed metadata removal, discard the in-flight record, and not touch the content store"):
    val cause = RuntimeException("store down")
    val cases = List(
      (removal = DeletePhotoResult.PhotoMissing, expected = RemovePhotoResult.PhotoMissing),
      (removal = DeletePhotoResult.RemoveFailed(cause), expected = RemovePhotoResult.RemoveFailed(cause))
    )
    cases.foreach: scenario =>
      val contents = ScriptedPhotoContentStore()
      val journal  = ScriptedPhotoWriteJournal()
      val manager  = buildPhotoManager(ScriptedPhotoStore(removal = scenario.removal), contents, journal)

      val removeResult = manager.remove(photo.id)

      assertEquals(removeResult, scenario.expected)
      assertEquals(contents.deleted.get(), Vector.empty)
      assertEquals(journal.discarded.get(), Vector(photo.id.value.toString))

  test("should fail the removal without touching the store when recording the in-flight write fails"):
    val cause   = RuntimeException("journal write failed")
    val photos  = ScriptedPhotoStore()
    val journal = ScriptedPhotoWriteJournal(removeRecording = PhotoWriteJournal.RecordRemoveResult.RecordFailed(cause))
    val manager = buildPhotoManager(photos, journal = journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(photos.removed.get(), Vector.empty)

  test("should restore metadata and surface the content delete reason when content deletion fails"):
    val cause   = RuntimeException("content store down")
    val photos  = ScriptedPhotoStore()
    val journal = ScriptedPhotoWriteJournal()
    val manager = buildPhotoManager(photos, ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(cause)), journal)

    val removeResult = manager.remove(photo.id)

    assertEquals(removeResult, RemovePhotoResult.RemoveFailed(cause))
    assertEquals(photos.added.get(), Vector(photo))
    assertEquals(journal.discarded.get(), Vector(photo.id.value.toString))

  test("should report both failures when content deletion fails and metadata restore also fails"):
    val contentDeleteCause = RuntimeException("content store down")
    val compensationCause  = RuntimeException("metadata restore failed")
    val photos             = ScriptedPhotoStore(addition = InsertPhotoResult.AddFailed(compensationCause))
    val contents           = ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(contentDeleteCause))

    buildPhotoManager(photos, contents).remove(photo.id) match
      case RemovePhotoResult.RemoveFailed(reason) =>
        assertEquals(reason.getCause, contentDeleteCause)
        assertEquals(reason.getSuppressed.toList, List(compensationCause))
      case other => fail(s"expected RemoveFailed, got $other")

  test("should report both failures when content deletion fails and plant is missing during metadata restore"):
    val contentDeleteCause = RuntimeException("content store down")
    val photos             = ScriptedPhotoStore(addition = InsertPhotoResult.PlantMissing)
    val contents           = ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(contentDeleteCause))

    buildPhotoManager(photos, contents).remove(photo.id) match
      case RemovePhotoResult.RemoveFailed(reason) =>
        val suppressed = reason.getSuppressed.head.getMessage
        assertEquals(reason.getCause, contentDeleteCause)
        assert(suppressed.contains("plant missing while restoring photo metadata"), suppressed)
      case other => fail(s"expected RemoveFailed, got $other")

  test("should surface a photo listing failure from the store"):
    val cause   = RuntimeException("store unavailable")
    val photos  = ScriptedPhotoStore(pages = Map((plantId -> firstPhotoPage) -> ListPhotosResult.ReadFailed(cause)))
    val manager = buildPhotoManager(photos)

    val listResult = manager.list(plantId, firstPhotoPage)

    assertEquals(listResult, ListPhotosResult.ReadFailed(cause))

  private case class ContentWrite(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent)
  private case class AddIntent(key: String, plant: PlantId, capturedAt: Instant, photo: PhotoId)

  final private class ScriptedPhotoStore(
      addition: InsertPhotoResult = InsertPhotoResult.Added(photo),
      removal: DeletePhotoResult = DeletePhotoResult.Removed(photo),
      pages: Map[(PlantId, PhotoWindow), ListPhotosResult] = Map.empty
  ) extends PhotoStore:
    val added   = AtomicReference(Vector.empty[PlantPhoto])
    val removed = AtomicReference(Vector.empty[PhotoId])

    def add(photo: PlantPhoto): InsertPhotoResult                   = added.updateAndGet(_ :+ photo).pipe(_ => addition)
    def remove(photo: PhotoId): DeletePhotoResult                   = removed.updateAndGet(_ :+ photo).pipe(_ => removal)
    def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
      pages.getOrElse(plant -> window, ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))

  final private class ScriptedPhotoContentStore(
      stored: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map((photo.id -> PhotoVariant.Original) -> PhotoReadResult.Read(photoContent)),
      saving: PhotoWriteResult = PhotoWriteResult.Written,
      deletion: PhotoWriteResult = PhotoWriteResult.Written
  ) extends PhotoContentStore:
    val saved   = AtomicReference(Vector.empty[ContentWrite])
    val deleted = AtomicReference(Vector.empty[PhotoId])

    def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult =
      saved.updateAndGet(_ :+ ContentWrite(photo = photo, original = original, thumbnail = thumbnail)).pipe(_ => saving)
    def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult = stored.getOrElse(photo -> variant, PhotoReadResult.ContentMissing)
    def delete(photo: PhotoId): PhotoWriteResult                     = deleted.updateAndGet(_ :+ photo).pipe(_ => deletion)

  final private class ScriptedPhotoWriteJournal(
      intents: Map[String, PhotoJournalFindResult] = Map.empty,
      addRecording: PhotoWriteJournal.RecordAddResult = PhotoWriteJournal.RecordAddResult.Recorded,
      removeRecording: PhotoWriteJournal.RecordRemoveResult = PhotoWriteJournal.RecordRemoveResult.Recorded(photo.id.value.toString),
      completion: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discarding: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  ) extends PhotoWriteJournal:
    val recordedAdds    = AtomicReference(Vector.empty[AddIntent])
    val recordedRemoves = AtomicReference(Vector.empty[PhotoId])
    val completed       = AtomicReference(Vector.empty[String])
    val discarded       = AtomicReference(Vector.empty[String])

    def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
      recordedAdds.updateAndGet(_ :+ AddIntent(key = idempotencyKey, plant = plant, capturedAt = capturedAt, photo = photo)).pipe(_ => addRecording)
    def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult =
      recordedRemoves.updateAndGet(_ :+ photo).pipe(_ => removeRecording)
    def markDone(key: String): PhotoJournalWriteResult = completed.updateAndGet(_ :+ key).pipe(_ => completion)
    def discard(key: String): PhotoJournalWriteResult  = discarded.updateAndGet(_ :+ key).pipe(_ => discarding)
    def findByKey(key: String): PhotoJournalFindResult = intents.getOrElse(key, PhotoJournalFindResult.NotFound)
    def list(): PhotoJournalListResult                 = PhotoJournalListResult.Listed(Vector.empty)

  private def buildPhotoManager(
      photos: PhotoStore = ScriptedPhotoStore(),
      contents: PhotoContentStore = ScriptedPhotoContentStore(),
      journal: PhotoWriteJournal = ScriptedPhotoWriteJournal(),
      thumbnail: ThumbnailDerivationResult = ThumbnailDerivationResult.Derived(expectedThumbnail)
  )(using ids: IdGenerator, clock: Clock) =
    val thumbnails: PhotoThumbnailGenerator = _ => thumbnail
    PhotoManager.make(using photos, contents, journal, thumbnails, ids, clock)
