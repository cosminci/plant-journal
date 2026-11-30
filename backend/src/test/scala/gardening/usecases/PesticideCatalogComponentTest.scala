package gardening.usecases

import gardening.ports.PesticideStore.{GetPesticidesResult, AddPesticideResult, GetPesticideResult, UpdatePesticideResult}
import gardening.usecases.PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.ports.{PesticideStore, PesticideCatalogMetricsApi}
import gardening.capabilities.{IdGenerator, TestImplicits}

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class PesticideCatalogComponentTest extends munit.FunSuite with TestImplicits:

  private val pesticideId   = PesticideId(buildUuid(32))
  private val pesticideData = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
  private val pesticide     = Pesticide(pesticideId, pesticideData, PesticideStatus.Active)
  private val archived      = pesticide.copy(status = PesticideStatus.Archived)

  test("should assign identifiers, list pesticides, and reject an edit or archive of a missing one"):
    val refs    = Refs()
    val catalog = buildCatalog(refs)

    val readResult    = catalog.getPesticides
    val addResult     = catalog.addPesticide(pesticideData)
    val editResult    = catalog.editPesticide(pesticideId, pesticideData)
    val archiveResult = catalog.archivePesticide(pesticideId)

    assertEquals(readResult, GetPesticidesResult.Read(Vector(pesticide)))
    assertEquals(addResult, AddPesticideResult.Added(pesticide))
    assertEquals(editResult, ChangePesticideResult.PesticideMissing)
    assertEquals(archiveResult, ChangePesticideResult.PesticideMissing)
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should edit an active pesticide's data and persist it unchanged from status"):
    val refs       = Refs()
    val editResult = buildCatalog(refs, getResult = GetPesticideResult.Read(pesticide)).editPesticide(pesticideId, pesticideData)

    assertEquals(editResult, ChangePesticideResult.Updated(pesticide))
    assertEquals(refs.updated.get(), Vector(pesticide))

  test("should archive an active pesticide"):
    val refs          = Refs()
    val archiveResult = buildCatalog(refs, getResult = GetPesticideResult.Read(pesticide)).archivePesticide(pesticideId)

    assertEquals(archiveResult, ChangePesticideResult.Updated(archived))
    assertEquals(refs.updated.get(), Vector(archived))

  test("should reject editing or re-archiving an already-archived pesticide without writing"):
    val refs          = Refs()
    val catalog       = buildCatalog(refs, getResult = GetPesticideResult.Read(archived))
    val editResult    = catalog.editPesticide(pesticideId, pesticideData)
    val archiveResult = catalog.archivePesticide(pesticideId)

    assertEquals(editResult, ChangePesticideResult.PesticideArchived)
    assertEquals(archiveResult, ChangePesticideResult.PesticideArchived)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should preserve pesticide catalog failures"):
    val readFailure  = RuntimeException("storage unavailable")
    val writeFailure = RuntimeException("write unavailable")
    val catalog      = buildCatalog(
      readResult = GetPesticidesResult.ReadFailed(readFailure),
      addResult = AddPesticideResult.AddFailed(readFailure),
      getResult = GetPesticideResult.ReadFailed(readFailure)
    )
    val writeFailingCatalog =
      buildCatalog(getResult = GetPesticideResult.Read(pesticide), updateResult = UpdatePesticideResult.UpdateFailed(writeFailure))

    val readResult          = catalog.getPesticides
    val addResult           = catalog.addPesticide(pesticideData)
    val editResult          = catalog.editPesticide(pesticideId, pesticideData)
    val archiveResult       = catalog.archivePesticide(pesticideId)
    val writeFailingEdit    = writeFailingCatalog.editPesticide(pesticideId, pesticideData)
    val writeFailingArchive = writeFailingCatalog.archivePesticide(pesticideId)

    assertEquals(readResult, GetPesticidesResult.ReadFailed(readFailure))
    assertEquals(addResult, AddPesticideResult.AddFailed(readFailure))
    assertEquals(editResult, ChangePesticideResult.UpdateFailed(readFailure))
    assertEquals(archiveResult, ChangePesticideResult.UpdateFailed(readFailure))
    assertEquals(writeFailingEdit, ChangePesticideResult.UpdateFailed(writeFailure))
    assertEquals(writeFailingArchive, ChangePesticideResult.UpdateFailed(writeFailure))

  test("should publish display names after reading the catalog"):
    val refs    = Refs()
    val catalog = buildCatalog(refs)

    val _ = catalog.getPesticides

    assertEquals(refs.displayNameWrites.get(), Vector(Vector(pesticideId -> "Sulfur")))

  test("should leave display names untouched when the startup read fails"):
    val refs    = Refs()
    val catalog = buildCatalog(refs, readResult = GetPesticidesResult.ReadFailed(RuntimeException("read failed")))

    val _ = catalog.getPesticides

    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should report unknown and archived selected pesticides as unavailable without publishing display names"):
    val refs       = Refs()
    val archivedId = PesticideId(buildUuid(33))
    val unknownId  = PesticideId(buildUuid(34))
    val catalog    = buildCatalog(refs, readResult = GetPesticidesResult.Read(Vector(pesticide, archived.copy(id = archivedId))))

    val result = catalog.findUnavailablePesticides(Set(pesticideId, archivedId, unknownId))

    assertEquals(result, FindUnavailablePesticidesResult.Checked(Set(archivedId, unknownId)))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should preserve a catalog read failure when finding unavailable pesticides"):
    val failure = RuntimeException("storage unavailable")
    val catalog = buildCatalog(readResult = GetPesticidesResult.ReadFailed(failure))

    assertEquals(catalog.findUnavailablePesticides(Set(pesticideId)), FindUnavailablePesticidesResult.ReadFailed(failure))

  private case class Refs(
      added: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty),
      updated: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty),
      displayNameWrites: AtomicReference[Vector[Vector[(PesticideId, String)]]] = AtomicReference(Vector.empty)
  )

  private def buildRecordingMetrics(refs: Refs): PesticideCatalogMetricsApi = new PesticideCatalogMetricsApi:
    def setPesticideDisplayNames(pesticides: Vector[(PesticideId, String)]): Unit =
      refs.displayNameWrites.updateAndGet(_ :+ pesticides): Unit

  private def buildCatalog(
      refs: Refs = Refs(),
      readResult: GetPesticidesResult = GetPesticidesResult.Read(Vector(pesticide)),
      addResult: AddPesticideResult = AddPesticideResult.Added(pesticide),
      getResult: GetPesticideResult = GetPesticideResult.RecordMissing,
      updateResult: UpdatePesticideResult = UpdatePesticideResult.Updated,
      nextId: () => UUID = () => pesticideId.value
  ) =
    val store = new PesticideStore:
      override def getPesticides: GetPesticidesResult                 = readResult
      override def getPesticide(id: PesticideId): GetPesticideResult  = getResult
      override def addPesticide(value: Pesticide): AddPesticideResult =
        refs.added.updateAndGet(_ :+ value).pipe(_ => addResult)
      override def updatePesticide(value: Pesticide): UpdatePesticideResult =
        refs.updated.updateAndGet(_ :+ value).pipe(_ => updateResult)
    PesticideCatalog.make(using store, () => nextId())(using log, buildRecordingMetrics(refs))
