package gardening.usecases

import gardening.ports.PhotoContentStore.{PhotoWriteResult, PhotoReadResult}
import gardening.ports.PhotoStore.GetPhotosResult
import gardening.ports.PhotoWriteJournal.{PhotoJournalWriteResult, PhotoJournalFindResult, PhotoJournalListResult}
import gardening.ports.PhotoStore.{InsertPhotoResult, DeletePhotoResult}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.ports.{PhotoStore, PhotoContentStore, PhotoWriteJournal}
import gardening.capabilities.TestImplicits
import gardening.usecases.PhotoWriteReconciler.{IntentOutcome, ReconcileResult}
import scodec.bits.ByteVector

import language.experimental.captureChecking

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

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
    val refs       = Refs()
    val recovery   = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      addPhotoResult = InsertPhotoResult.Added(photo),
      getOriginalResult = PhotoReadResult.Read(original),
      getThumbnailResult = PhotoReadResult.Read(thumbnail)
    )

    val result = recovery.reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.markedDoneKeys.get(), Vector(key))
    assertEquals(refs.discardedKeys.get(), Vector.empty)
    assertEquals(refs.deletedContentIds.get(), Vector.empty)
    assertEquals(refs.writeSteps.get(), Vector(WriteStep.AddMetadata, WriteStep.MarkDone))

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
    val refs = Refs()

    val result = buildPhotoWriteReconciler(refs, listResult = PhotoJournalListResult.Listed(Vector(doneAdd))).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.deletedContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector(key))
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)

  test("should finish an interrupted removal whose metadata delete never ran, then discard its intent"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingRemove)),
      removePhotoResult = DeletePhotoResult.Removed(photo)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(pendingRemove.key))))
    assertEquals(refs.removedPhotoIds.get(), Vector(photoId))
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(photoId.value.toString))
    assertEquals(refs.writeSteps.get(), Vector(WriteStep.RemoveMetadata, WriteStep.DeleteContent, WriteStep.Discard))

  test("should finish an interrupted removal whose metadata delete already landed, then discard its intent"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingRemove)),
      removePhotoResult = DeletePhotoResult.PhotoMissing
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(pendingRemove.key))))
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(photoId.value.toString))
    assertEquals(refs.writeSteps.get(), Vector(WriteStep.RemoveMetadata, WriteStep.DeleteContent, WriteStep.Discard))

  test("should reconcile every listed intent in one pass"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(refs, listResult = PhotoJournalListResult.Listed(Vector(doneAdd, pendingRemove))).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key), IntentOutcome.Reconciled(pendingRemove.key))))
    assertEquals(refs.discardedKeys.get().toSet, Set(key, photoId.value.toString))

  test("should report failure and leave the intent pending when marking a finished add done fails"):
    val refs    = Refs()
    val failure = RuntimeException("journal down")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      markDoneResult = PhotoJournalWriteResult.RecordFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.addedPhotos.get(), Vector(photo))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should report a discard failure without raising"):
    val refs    = Refs()
    val failure = RuntimeException("journal down")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(doneAdd)),
      discardResult = PhotoJournalWriteResult.RecordFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.discardedKeys.get(), Vector(key))

  test("should discard a pending add whose original never landed, after cleaning up any partial content"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      getOriginalResult = PhotoReadResult.ContentMissing
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(key))
    assertEquals(refs.writeSteps.get(), Vector(WriteStep.DeleteContent, WriteStep.Discard))

  test("should leave a pending add's intent when cleaning up its partial content fails"):
    val refs    = Refs()
    val failure = RuntimeException("disk full")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      getOriginalResult = PhotoReadResult.ContentMissing,
      deleteContentResult = PhotoWriteResult.WriteFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(key, failure))))
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should discard a pending add whose thumbnail never landed, after cleaning up any partial content"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      getThumbnailResult = PhotoReadResult.ContentMissing
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(key))
    assertEquals(refs.writeSteps.get(), Vector(WriteStep.DeleteContent, WriteStep.Discard))

  test("should clean up and discard when finishing a landed add finds the plant now missing"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      addPhotoResult = InsertPhotoResult.PlantMissing
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(key))
    assertEquals(refs.markedDoneKeys.get(), Vector.empty)

  test("should clean up and discard when finishing a landed add fails"):
    val refs = Refs()

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd)),
      addPhotoResult = InsertPhotoResult.AddFailed(RuntimeException("store down"))
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.Reconciled(key))))
    assertEquals(refs.deletedContentIds.get(), Vector(photoId))
    assertEquals(refs.discardedKeys.get(), Vector(key))

  test("should leave the intent for the next startup when the metadata delete retry fails"):
    val refs    = Refs()
    val failure = RuntimeException("store down")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingRemove)),
      removePhotoResult = DeletePhotoResult.RemoveFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(refs.deletedContentIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should leave the intent for the next startup when the removal's content cleanup fails"):
    val refs    = Refs()
    val failure = RuntimeException("disk full")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingRemove)),
      removePhotoResult = DeletePhotoResult.Removed(photo),
      deleteContentResult = PhotoWriteResult.WriteFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should do nothing when the journal cannot be listed"):
    val refs    = Refs()
    val failure = RuntimeException("journal unavailable")

    val result = buildPhotoWriteReconciler(refs, listResult = PhotoJournalListResult.ListFailed(failure)).reconcile()

    assertEquals(result, ReconcileResult.ListFailed(failure))
    assertEquals(refs.addedPhotos.get(), Vector.empty)
    assertEquals(refs.removedPhotoIds.get(), Vector.empty)
    assertEquals(refs.discardedKeys.get(), Vector.empty)

  test("should distinguish a missing journal intent from a storage failure"):
    val refs    = Refs()
    val failure = RuntimeException("journal down")

    val result = buildPhotoWriteReconciler(
      refs,
      listResult = PhotoJournalListResult.Listed(Vector(pendingAdd, pendingRemove)),
      markDoneResult = PhotoJournalWriteResult.IntentMissing,
      discardResult = PhotoJournalWriteResult.RecordFailed(failure)
    ).reconcile()

    assertEquals(result, ReconcileResult.Listed(Vector(IntentOutcome.IntentMissing(key), IntentOutcome.ReconcileFailed(pendingRemove.key, failure))))

  private enum WriteStep:
    case AddMetadata, RemoveMetadata, DeleteContent, MarkDone, Discard

  final private case class Refs():
    val addedPhotos: AtomicReference[Vector[PlantPhoto]]    = AtomicReference(Vector.empty)
    val removedPhotoIds: AtomicReference[Vector[PhotoId]]   = AtomicReference(Vector.empty)
    val deletedContentIds: AtomicReference[Vector[PhotoId]] = AtomicReference(Vector.empty)
    val markedDoneKeys: AtomicReference[Vector[String]]     = AtomicReference(Vector.empty)
    val discardedKeys: AtomicReference[Vector[String]]      = AtomicReference(Vector.empty)
    val writeSteps: AtomicReference[Vector[WriteStep]]      = AtomicReference(Vector.empty)

  private def buildPhotoWriteReconciler(
      refs: Refs,
      listResult: PhotoJournalListResult,
      addPhotoResult: InsertPhotoResult = InsertPhotoResult.Added(photo),
      removePhotoResult: DeletePhotoResult = DeletePhotoResult.Removed(photo),
      getOriginalResult: PhotoReadResult = PhotoReadResult.Read(photoContent),
      getThumbnailResult: PhotoReadResult = PhotoReadResult.Read(expectedThumbnail),
      deleteContentResult: PhotoWriteResult = PhotoWriteResult.Written,
      markDoneResult: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded,
      discardResult: PhotoJournalWriteResult = PhotoJournalWriteResult.Recorded
  ) =
    val store = new PhotoStore:
      override def addPhoto(photo: PlantPhoto): InsertPhotoResult =
        val _ = refs.writeSteps.updateAndGet(_ :+ WriteStep.AddMetadata)
        refs.addedPhotos.updateAndGet(_ :+ photo).pipe(_ => addPhotoResult)
      override def removePhoto(photo: PhotoId): DeletePhotoResult =
        val _ = refs.writeSteps.updateAndGet(_ :+ WriteStep.RemoveMetadata)
        refs.removedPhotoIds.updateAndGet(_ :+ photo).pipe(_ => removePhotoResult)
      override def getPhotos(plant: PlantId, window: PhotoWindow): GetPhotosResult =
        GetPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false))
    val contentStore = new PhotoContentStore:
      override def put(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult = PhotoWriteResult.Written
      override def get(photo: PhotoId, variant: PhotoVariant): PhotoReadResult                            = variant match
        case PhotoVariant.Original  => getOriginalResult
        case PhotoVariant.Thumbnail => getThumbnailResult
      override def delete(photo: PhotoId): PhotoWriteResult =
        val _ = refs.writeSteps.updateAndGet(_ :+ WriteStep.DeleteContent)
        refs.deletedContentIds.updateAndGet(_ :+ photo).pipe(_ => deleteContentResult)
    val journal = new PhotoWriteJournal:
      override def recordAdd(idempotencyKey: String, plant: PlantId, capturedAt: Instant, photo: PhotoId): PhotoWriteJournal.RecordAddResult =
        PhotoWriteJournal.RecordAddResult.Recorded
      override def recordRemove(photo: PhotoId): PhotoWriteJournal.RecordRemoveResult =
        PhotoWriteJournal.RecordRemoveResult.Recorded(photo.value.toString)
      override def markDone(key: String): PhotoJournalWriteResult =
        val _ = refs.writeSteps.updateAndGet(_ :+ WriteStep.MarkDone)
        refs.markedDoneKeys.updateAndGet(_ :+ key).pipe(_ => markDoneResult)
      override def discard(key: String): PhotoJournalWriteResult =
        val _ = refs.writeSteps.updateAndGet(_ :+ WriteStep.Discard)
        refs.discardedKeys.updateAndGet(_ :+ key).pipe(_ => discardResult)
      override def findByKey(key: String): PhotoJournalFindResult = PhotoJournalFindResult.NotFound
      override def list(): PhotoJournalListResult                 = listResult
    PhotoWriteReconciler.make(using store, contentStore, journal)
