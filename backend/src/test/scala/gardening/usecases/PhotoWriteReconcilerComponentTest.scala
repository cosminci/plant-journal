package gardening.usecases

import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.ports.PhotoContentStore.{PhotoReadResult, PhotoWriteResult}
import gardening.ports.PhotoStore.{DeletePhotoResult, InsertPhotoResult, ListPhotosResult}
import gardening.ports.PhotoWriteJournal.{PhotoJournalFindResult, PhotoJournalListResult, PhotoJournalWriteResult}
import gardening.ports.{PhotoContentStore, PhotoStore, PhotoWriteJournal}
import gardening.usecases.PhotoWriteReconciler.{IntentOutcome, ReconcileResult}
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
    val journal    = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingAdd)))
    val photos     = ScriptedPhotoStore()
    val stored     = Map(
      (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(original),
      (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(thumbnail)
    )
    val contents   = ScriptedPhotoContentStore(stored = stored)
    val reconciler = buildPhotoWriteReconciler(journal, photos, contents)

    val result = reconciler.reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(photos.added.get(), Vector(photo))
    assertEquals(journal.completed.get(), Vector(key))
    assertEquals(journal.discarded.get(), Vector.empty)
    assertEquals(contents.deleted.get(), Vector.empty)

  private val date              = Instant.parse("2026-01-01T00:00:00Z")
  private val plantId           = PlantId(buildUuid(1).toString)
  private val photoId           = PhotoId(buildUuid(21))
  private val photo             = PlantPhoto(photoId, plantId, date)
  private val photoContent      = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), Jpeg)
  private val expectedThumbnail = PhotoContent(ByteVector(Array[Byte](9, 9, 9)), Jpeg)
  private val key               = "idem-1"

  private val doneAdd       = PhotoWriteIntent.Add(key, PhotoWriteIntentStatus.Done, plantId, date, photoId)
  private val pendingAdd    = PhotoWriteIntent.Add(key, PhotoWriteIntentStatus.Pending, plantId, date, photoId)
  private val pendingRemove = PhotoWriteIntent.Remove(photoId.value.toString, PhotoWriteIntentStatus.Pending, photoId)

  test("should discard an already-done add intent without recreating the photo"):
    val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(doneAdd)))
    val photos   = ScriptedPhotoStore()
    val contents = ScriptedPhotoContentStore()

    val result = buildPhotoWriteReconciler(journal, photos, contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(photos.added.get(), Vector.empty)
    assertEquals(contents.deleted.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector(key))
    assertEquals(journal.completed.get(), Vector.empty)

  test("should finish an interrupted removal, whether or not its metadata delete landed, then discard its intent"):
    val removals = List(DeletePhotoResult.Removed(photo), DeletePhotoResult.PhotoMissing)
    removals.foreach: removal =>
      val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingRemove)))
      val photos   = ScriptedPhotoStore(removal = removal)
      val contents = ScriptedPhotoContentStore()

      val result = buildPhotoWriteReconciler(journal, photos, contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(pendingRemove.key))))
      assertEquals(photos.removed.get(), Vector(photoId))
      assertEquals(contents.deleted.get(), Vector(photoId))
      assertEquals(journal.discarded.get(), Vector(photoId.value.toString))

  test("should reconcile every listed intent in one pass"):
    val journal = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(doneAdd, pendingRemove)))

    val result = buildPhotoWriteReconciler(journal).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key), IntentOutcome.Reconciled(pendingRemove.key))))
    assertEquals(journal.discarded.get(), Vector(key, photoId.value.toString))

  test("should report failure and leave the intent pending when marking a finished add done fails"):
    val failure = RuntimeException("journal down")
    val journal =
      ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingAdd)), completion = PhotoJournalWriteResult.RecordFailed(failure))
    val photos = ScriptedPhotoStore()

    val result = buildPhotoWriteReconciler(journal, photos).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(photos.added.get(), Vector(photo))
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should report a discard failure without raising"):
    val failure = RuntimeException("journal down")
    val journal =
      ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(doneAdd)), discarding = PhotoJournalWriteResult.RecordFailed(failure))

    val result = buildPhotoWriteReconciler(journal).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(journal.discarded.get(), Vector(key))

  test("should discard a pending add with partial content, after cleaning that content up"):
    val partials = List(
      Map((photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(expectedThumbnail)),
      Map((photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(photoContent))
    )
    partials.foreach: stored =>
      val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingAdd)))
      val photos   = ScriptedPhotoStore()
      val contents = ScriptedPhotoContentStore(stored = stored)

      val result = buildPhotoWriteReconciler(journal, photos, contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
      assertEquals(photos.added.get(), Vector.empty)
      assertEquals(contents.deleted.get(), Vector(photoId))
      assertEquals(journal.discarded.get(), Vector(key))

  test("should leave a pending add's intent when cleaning up its partial content fails"):
    val failure  = RuntimeException("disk full")
    val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingAdd)))
    val contents = ScriptedPhotoContentStore(
      stored = Map((photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(expectedThumbnail)),
      deletion = PhotoWriteResult.WriteFailed(failure)
    )

    val result = buildPhotoWriteReconciler(journal, contents = contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(contents.deleted.get(), Vector(photoId))
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should clean up and discard when finishing a landed add fails or finds the plant missing"):
    val additions = List(InsertPhotoResult.PlantMissing, InsertPhotoResult.AddFailed(RuntimeException("store down")))
    additions.foreach: addition =>
      val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingAdd)))
      val contents = ScriptedPhotoContentStore()

      val result = buildPhotoWriteReconciler(journal, ScriptedPhotoStore(addition = addition), contents).reconcile()

      assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
      assertEquals(contents.deleted.get(), Vector(photoId))
      assertEquals(journal.discarded.get(), Vector(key))
      assertEquals(journal.completed.get(), Vector.empty)

  test("should leave the intent for the next startup when the metadata delete retry fails"):
    val failure  = RuntimeException("store down")
    val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingRemove)))
    val contents = ScriptedPhotoContentStore()

    val result = buildPhotoWriteReconciler(journal, ScriptedPhotoStore(removal = DeletePhotoResult.RemoveFailed(failure)), contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(contents.deleted.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should leave the intent for the next startup when the removal's content cleanup fails"):
    val failure  = RuntimeException("disk full")
    val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.Listed(Vector(pendingRemove)))
    val contents = ScriptedPhotoContentStore(deletion = PhotoWriteResult.WriteFailed(failure))

    val result = buildPhotoWriteReconciler(journal, contents = contents).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should do nothing when the journal cannot be listed"):
    val failure  = RuntimeException("journal unavailable")
    val journal  = ScriptedPhotoWriteJournal(PhotoJournalListResult.ListFailed(failure))
    val photos   = ScriptedPhotoStore()
    val contents = ScriptedPhotoContentStore()

    val result = buildPhotoWriteReconciler(journal, photos, contents).reconcile()

    assertEquals(result, ReconcileResult.ListFailed(failure))
    assertEquals(photos.added.get(), Vector.empty)
    assertEquals(photos.removed.get(), Vector.empty)
    assertEquals(contents.deleted.get(), Vector.empty)
    assertEquals(journal.completed.get(), Vector.empty)
    assertEquals(journal.discarded.get(), Vector.empty)

  test("should distinguish a missing journal intent from a storage failure"):
    val failure = RuntimeException("journal down")
    val journal = ScriptedPhotoWriteJournal(
      PhotoJournalListResult.Listed(Vector(pendingAdd, pendingRemove)),
      completion = PhotoJournalWriteResult.IntentMissing,
      discarding = PhotoJournalWriteResult.RecordFailed(failure)
    )

    val result = buildPhotoWriteReconciler(journal).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.IntentMissing(key), IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))

  private val savedContents = Map(
    (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(photoContent),
    (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(expectedThumbnail)
  )

  final private class ScriptedPhotoStore(
      addition: InsertPhotoResult = InsertPhotoResult.Added(photo),
      removal: DeletePhotoResult = DeletePhotoResult.Removed(photo)
  ) extends PhotoStore:
    val added   = AtomicReference(Vector.empty[PlantPhoto])
    val removed = AtomicReference(Vector.empty[PhotoId])

    def add(photo: PlantPhoto): InsertPhotoResult                   = added.updateAndGet(_ :+ photo).pipe(_ => addition)
    def remove(photo: PhotoId): DeletePhotoResult                   = removed.updateAndGet(_ :+ photo).pipe(_ => removal)
    def list(plant: PlantId, window: PhotoWindow): ListPhotosResult = fail("unexpected photo listing")

  final private class ScriptedPhotoContentStore(
      stored: Map[(PhotoId, PhotoVariant), PhotoReadResult] = savedContents,
      deletion: PhotoWriteResult = PhotoWriteResult.Written
  ) extends PhotoContentStore:
    val deleted = AtomicReference(Vector.empty[PhotoId])

    def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult = fail("unexpected content write")
    def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult = stored.getOrElse(photo -> variant, PhotoReadResult.ContentMissing)
    def delete(photo: PhotoId): PhotoWriteResult                     = deleted.updateAndGet(_ :+ photo).pipe(_ => deletion)

  final private class ScriptedPhotoWriteJournal(
      listed: PhotoJournalListResult,
      completion: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discarding: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  ) extends PhotoWriteJournal:
    val completed = AtomicReference(Vector.empty[String])
    val discarded = AtomicReference(Vector.empty[String])

    def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
      fail("unexpected add intent")
    def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult = fail("unexpected remove intent")
    def markDone(key: String): PhotoJournalWriteResult                     = completed.updateAndGet(_ :+ key).pipe(_ => completion)
    def discard(key: String): PhotoJournalWriteResult                      = discarded.updateAndGet(_ :+ key).pipe(_ => discarding)
    def findByKey(key: String): PhotoJournalFindResult                     = fail("unexpected intent lookup")
    def list(): PhotoJournalListResult                                     = listed

  private def buildPhotoWriteReconciler(
      journal: PhotoWriteJournal,
      photos: PhotoStore = ScriptedPhotoStore(),
      contents: PhotoContentStore = ScriptedPhotoContentStore()
  ) = PhotoWriteReconciler.make(using photos, contents, journal)
