package gardening.usecases.photos

import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.usecases.photos.PhotoContentStore.{PhotoReadResult, PhotoWriteResult}
import gardening.usecases.photos.PhotoStore.{DeletePhotoResult, InsertPhotoResult, ListPhotosResult}
import gardening.usecases.photos.PhotoWriteJournal.{PhotoJournalFindResult, PhotoJournalListResult, PhotoJournalWriteResult}
import gardening.usecases.photos.PhotoWriteReconciler.{IntentOutcome, ReconcileResult}
import gardening.usecases.photos.{PhotoContentStore, PhotoStore, PhotoWriteJournal}
import scodec.bits.ByteVector

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

import language.experimental.captureChecking

class PhotoWriteReconcilerComponentTest extends munit.FunSuite with TestImplicits:

  test("should restore a pending add whose content fully landed and mark it done"):
    val plantId    = PlantId(buildUuid(1).toString)
    val photoId    = PhotoId(buildUuid(21))
    val capturedAt = Instant.parse("2026-01-01T00:00:00Z")
    val key        = "idem-1"
    val photo      = PlantPhoto(photoId, plantId, capturedAt)
    val pendingAdd = PhotoWriteIntent.Add(key, PhotoWriteIntentStatus.Pending, plantId, capturedAt, photoId)
    val original   = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
    val thumbnail  = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
    val journal    = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingAdd)), markDone = PhotoJournalWriteResult.Recorded)
    val stored     = Map(
      (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(original),
      (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(thumbnail)
    )
    val photos     = PhotoReplies(add = InsertPhotoResult.Added(photo))
    val contents   = ContentReplies(read = stored)
    val refs       = Refs()
    val reconciler = buildPhotoWriteReconciler(refs, journal, photos, contents)

    val result = reconciler.reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.markedDone.get(), Vector(key))
    assertEquals(refs.discarded.get(), Vector.empty)
    assertEquals(refs.deletedContents.get(), Vector.empty)

  private val date              = Instant.parse("2026-01-01T00:00:00Z")
  private val plantId           = PlantId(buildUuid(1).toString)
  private val photoId           = PhotoId(buildUuid(21))
  private val photo             = PlantPhoto(photoId, plantId, date)
  private val photoContent      = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
  private val expectedThumbnail = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
  private val key               = "idem-1"

  private val doneAdd       = PhotoWriteIntent.Add(key, PhotoWriteIntentStatus.Done, plantId, date, photoId)
  private val pendingRemove = PhotoWriteIntent.Remove(photoId.value.toString, PhotoWriteIntentStatus.Pending, photoId)

  test("should discard an already-done add intent without recreating the photo"):
    val journal = JournalReplies(PhotoJournalListResult.Listed(Vector(doneAdd)), discard = PhotoJournalWriteResult.Recorded)
    val refs    = Refs()

    val result = buildPhotoWriteReconciler(refs, journal).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.deletedContents.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector(key))
    assertEquals(refs.markedDone.get(), Vector.empty)

  test("should finish an interrupted removal, whether or not its metadata delete landed, then discard its intent"):
    val removals = List(DeletePhotoResult.Removed(photo), DeletePhotoResult.PhotoMissing)
    removals.foreach: removal =>
      val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingRemove)), discard = PhotoJournalWriteResult.Recorded)
      val photos   = PhotoReplies(remove = removal)
      val contents = ContentReplies(delete = PhotoWriteResult.Written)
      val refs     = Refs()

      val result = buildPhotoWriteReconciler(refs, journal, photos, contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(pendingRemove.key))))
      assertEquals(refs.removedPhotos.get(), Vector(photoId))
      assertEquals(refs.deletedContents.get(), Vector(photoId))
      assertEquals(refs.discarded.get(), Vector(photoId.value.toString))

  test("should reconcile every listed intent in one pass"):
    val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(doneAdd, pendingRemove)), discard = PhotoJournalWriteResult.Recorded)
    val photos   = PhotoReplies(remove = DeletePhotoResult.Removed(photo))
    val contents = ContentReplies(delete = PhotoWriteResult.Written)
    val refs     = Refs()

    val result = buildPhotoWriteReconciler(refs, journal, photos, contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key), IntentOutcome.Reconciled(pendingRemove.key))))
    assertEquals(refs.discarded.get(), Vector(key, photoId.value.toString))

  private val pendingAdd    = PhotoWriteIntent.Add(key, PhotoWriteIntentStatus.Pending, plantId, date, photoId)
  private val savedContents = Map(
    (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(photoContent),
    (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(expectedThumbnail)
  )

  test("should report failure and leave the intent pending when marking a finished add done fails"):
    val failure = RuntimeException("journal down")
    val journal =
      JournalReplies(PhotoJournalListResult.Listed(Vector(pendingAdd)), markDone = PhotoJournalWriteResult.RecordFailed(failure))
    val photos   = PhotoReplies(add = InsertPhotoResult.Added(photo))
    val contents = ContentReplies(read = savedContents)
    val refs     = Refs()

    val result = buildPhotoWriteReconciler(refs, journal, photos, contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should report a discard failure without raising"):
    val failure = RuntimeException("journal down")
    val journal =
      JournalReplies(PhotoJournalListResult.Listed(Vector(doneAdd)), discard = PhotoJournalWriteResult.RecordFailed(failure))
    val refs = Refs()

    val result = buildPhotoWriteReconciler(refs, journal).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.discarded.get(), Vector(key))

  private val thumbnailOnly = Map(
    (photoId -> PhotoVariant.Original)  -> PhotoReadResult.ContentMissing,
    (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(expectedThumbnail)
  )

  test("should discard a pending add with partial content, after cleaning that content up"):
    val originalOnly = Map(
      (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(photoContent),
      (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.ContentMissing
    )
    List(thumbnailOnly, originalOnly).foreach: stored =>
      val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingAdd)), discard = PhotoJournalWriteResult.Recorded)
      val contents = ContentReplies(read = stored, delete = PhotoWriteResult.Written)
      val refs     = Refs()

      val result = buildPhotoWriteReconciler(refs, journal, contents = contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
      assertEquals(refs.addedPhotos.get(), Vector.empty)
      assertEquals(refs.deletedContents.get(), Vector(photoId))
      assertEquals(refs.discarded.get(), Vector(key))

  test("should leave a pending add's intent when cleaning up its partial content fails"):
    val failure  = RuntimeException("disk full")
    val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingAdd)))
    val contents = ContentReplies(read = thumbnailOnly, delete = PhotoWriteResult.WriteFailed(failure))
    val refs     = Refs()

    val result = buildPhotoWriteReconciler(refs, journal, contents = contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.deletedContents.get(), Vector(photoId))
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should clean up and discard when finishing a landed add fails or finds the plant missing"):
    val additions = List(InsertPhotoResult.PlantMissing, InsertPhotoResult.AddFailed(RuntimeException("store down")))
    additions.foreach: addition =>
      val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingAdd)), discard = PhotoJournalWriteResult.Recorded)
      val photos   = PhotoReplies(add = addition)
      val contents = ContentReplies(read = savedContents, delete = PhotoWriteResult.Written)
      val refs     = Refs()

      val result = buildPhotoWriteReconciler(refs, journal, photos, contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
      assertEquals(refs.deletedContents.get(), Vector(photoId))
      assertEquals(refs.discarded.get(), Vector(key))
      assertEquals(refs.markedDone.get(), Vector.empty)

  test("should leave the intent for the next startup when the metadata delete retry fails"):
    val failure = RuntimeException("store down")
    val journal = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingRemove)))
    val photos  = PhotoReplies(remove = DeletePhotoResult.RemoveFailed(failure))
    val refs    = Refs()

    val result = buildPhotoWriteReconciler(refs, journal, photos).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(refs.deletedContents.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should leave the intent for the next startup when the removal's content cleanup fails"):
    val failure  = RuntimeException("disk full")
    val journal  = JournalReplies(PhotoJournalListResult.Listed(Vector(pendingRemove)))
    val photos   = PhotoReplies(remove = DeletePhotoResult.Removed(photo))
    val contents = ContentReplies(delete = PhotoWriteResult.WriteFailed(failure))
    val refs     = Refs()

    val result = buildPhotoWriteReconciler(refs, journal, photos, contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should do nothing when the journal cannot be listed"):
    val failure = RuntimeException("journal unavailable")
    val journal = JournalReplies(PhotoJournalListResult.ListFailed(failure))
    val refs    = Refs()

    val result = buildPhotoWriteReconciler(refs, journal).reconcile()

    assertEquals(result, ReconcileResult.ListFailed(failure))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.removedPhotos.get(), Vector.empty)
    assertEquals(refs.deletedContents.get(), Vector.empty)
    assertEquals(refs.markedDone.get(), Vector.empty)
    assertEquals(refs.discarded.get(), Vector.empty)

  test("should distinguish a missing journal intent from a storage failure"):
    val failure = RuntimeException("journal down")
    val journal = JournalReplies(
      PhotoJournalListResult.Listed(Vector(pendingAdd, pendingRemove)),
      markDone = PhotoJournalWriteResult.IntentMissing,
      discard = PhotoJournalWriteResult.RecordFailed(failure)
    )
    val photos   = PhotoReplies(add = InsertPhotoResult.Added(photo), remove = DeletePhotoResult.Removed(photo))
    val contents = ContentReplies(read = savedContents, delete = PhotoWriteResult.Written)

    val result = buildPhotoWriteReconciler(journal = journal, photos = photos, contents = contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.IntentMissing(key), IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))

  final private case class Refs():
    val addedPhotos     = AtomicReference(Vector.empty[PlantPhoto])
    val removedPhotos   = AtomicReference(Vector.empty[PhotoId])
    val deletedContents = AtomicReference(Vector.empty[PhotoId])
    val markedDone      = AtomicReference(Vector.empty[String])
    val discarded       = AtomicReference(Vector.empty[String])

  final private case class JournalReplies(
      list: PhotoJournalListResult,
      markDone: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discard: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  )

  final private case class PhotoReplies(
      add: InsertPhotoResult = InsertPhotoResult.Added(photo),
      remove: DeletePhotoResult = DeletePhotoResult.Removed(photo)
  )

  final private case class ContentReplies(
      read: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map.empty,
      delete: PhotoWriteResult = PhotoWriteResult.Written
  )

  private def buildPhotoWriteReconciler(
      refs: Refs = Refs(),
      journal: JournalReplies,
      photos: PhotoReplies = PhotoReplies(),
      contents: ContentReplies = ContentReplies()
  ) =
    val photoStore = new PhotoStore:
      def add(photo: PlantPhoto): InsertPhotoResult                   = refs.addedPhotos.updateAndGet(_ :+ photo).pipe(_ => photos.add)
      def remove(photo: PhotoId): DeletePhotoResult                   = refs.removedPhotos.updateAndGet(_ :+ photo).pipe(_ => photos.remove)
      def list(plant: PlantId, window: PhotoWindow): ListPhotosResult = fail("unexpected photo listing")
    val contentStore = new PhotoContentStore:
      def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult = fail("unexpected content write")
      def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult                             =
        contents.read.getOrElse(photo -> variant, fail(s"unexpected read of $variant for $photo"))
      def delete(photo: PhotoId): PhotoWriteResult = refs.deletedContents.updateAndGet(_ :+ photo).pipe(_ => contents.delete)
    val writeJournal = new PhotoWriteJournal:
      def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
        fail("unexpected add intent")
      def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult = fail("unexpected remove intent")
      def markDone(key: String): PhotoJournalWriteResult                     = refs.markedDone.updateAndGet(_ :+ key).pipe(_ => journal.markDone)
      def discard(key: String): PhotoJournalWriteResult                      = refs.discarded.updateAndGet(_ :+ key).pipe(_ => journal.discard)
      def findByKey(key: String): PhotoJournalFindResult                     = fail("unexpected intent lookup")
      def list(): PhotoJournalListResult                                     = journal.list
    PhotoWriteReconciler.make(using photoStore, contentStore, writeJournal)
