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

  test("should add an active pesticide with a generated identifier"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, addResult = AddPesticideResult.Added(pesticide))

    assertEquals(catalog.addPesticide(data), AddPesticideResult.Added(pesticide))
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should list pesticides and publish their display names"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, readResult = GetPesticidesResult.Read(Vector(pesticide)))

    assertEquals(catalog.getPesticides, GetPesticidesResult.Read(Vector(pesticide)))
    assertEquals(refs.displayNameWrites.get(), Vector(Vector(pesticide.id -> "Sulfur")))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should edit an active pesticide's data while preserving its status"):
    val withoutInfo = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val previous    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val revised     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("3g/L").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    val refs        = Refs()

    cases.foreach: scenario =>
      val callsBefore = refs.updated.get()
      val existing    = Pesticide(PesticideId(buildUuid(32)), scenario.before, PesticideStatus.Active)
      val edited      = existing.copy(data = scenario.after)
      val catalog     = buildPesticideCatalog(refs, getResult = GetPesticideResult.Read(existing))

      assertEquals(catalog.editPesticide(existing.id, scenario.after), ChangePesticideResult.Updated(edited))
      assertEquals(refs.updated.get(), callsBefore :+ edited)

  test("should archive an active pesticide"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val existing = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived = existing.copy(status = PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  = buildPesticideCatalog(refs, getResult = GetPesticideResult.Read(existing))

    assertEquals(catalog.archivePesticide(existing.id), ChangePesticideResult.Updated(archived))
    assertEquals(refs.updated.get(), Vector(archived))

  test("should report unknown and archived selected pesticides as unavailable without publishing display names"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val active    = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived  = Pesticide(PesticideId(buildUuid(33)), data, PesticideStatus.Archived)
    val unknownId = PesticideId(buildUuid(34))
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, readResult = GetPesticidesResult.Read(Vector(active, archived)))

    val result = catalog.findUnavailablePesticides(Set(active.id, archived.id, unknownId))

    assertEquals(result, FindUnavailablePesticidesResult.Checked(Set(archived.id, unknownId)))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should reject editing or archiving a missing pesticide without writing"):
    val id      = PesticideId(buildUuid(32))
    val data    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, getResult = GetPesticideResult.RecordMissing)

    assertEquals(catalog.editPesticide(id, data), ChangePesticideResult.PesticideMissing)
    assertEquals(catalog.archivePesticide(id), ChangePesticideResult.PesticideMissing)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived pesticide without writing"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val archived = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  = buildPesticideCatalog(refs, getResult = GetPesticideResult.Read(archived))

    assertEquals(catalog.editPesticide(archived.id, data), ChangePesticideResult.PesticideArchived)
    assertEquals(catalog.archivePesticide(archived.id), ChangePesticideResult.PesticideArchived)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should preserve pesticide catalog read and write failures"):
    val data         = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val pesticide    = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val readFailure  = RuntimeException("storage unavailable")
    val writeFailure = RuntimeException("write unavailable")
    val refs         = Refs()
    val catalog      = buildPesticideCatalog(
      refs,
      readResult = GetPesticidesResult.ReadFailed(readFailure),
      addResult = AddPesticideResult.AddFailed(readFailure),
      getResult = GetPesticideResult.ReadFailed(readFailure)
    )
    val writeFailingCatalog =
      buildPesticideCatalog(
        refs,
        getResult = GetPesticideResult.Read(pesticide),
        updateResult = UpdatePesticideResult.UpdateFailed(writeFailure)
      )

    assertEquals(catalog.getPesticides, GetPesticidesResult.ReadFailed(readFailure))
    assertEquals(catalog.addPesticide(data), AddPesticideResult.AddFailed(readFailure))
    assertEquals(catalog.editPesticide(pesticide.id, data), ChangePesticideResult.UpdateFailed(readFailure))
    assertEquals(catalog.archivePesticide(pesticide.id), ChangePesticideResult.UpdateFailed(readFailure))
    assertEquals(writeFailingCatalog.editPesticide(pesticide.id, data), ChangePesticideResult.UpdateFailed(writeFailure))
    assertEquals(writeFailingCatalog.archivePesticide(pesticide.id), ChangePesticideResult.UpdateFailed(writeFailure))
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector(pesticide, pesticide.copy(status = PesticideStatus.Archived)))

  test("should leave display names untouched when the catalog read fails"):
    val failure = RuntimeException("read failed")
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, readResult = GetPesticidesResult.ReadFailed(failure))

    assertEquals(catalog.getPesticides, GetPesticidesResult.ReadFailed(failure))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should preserve a catalog read failure when finding unavailable pesticides"):
    val failure = RuntimeException("storage unavailable")
    val id      = PesticideId(buildUuid(32))
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, readResult = GetPesticidesResult.ReadFailed(failure))

    assertEquals(catalog.findUnavailablePesticides(Set(id)), FindUnavailablePesticidesResult.ReadFailed(failure))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  final private case class Refs(
      added: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty),
      updated: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty),
      displayNameWrites: AtomicReference[Vector[Vector[(PesticideId, String)]]] = AtomicReference(Vector.empty)
  )

  private def buildPesticideCatalog(
      refs: Refs,
      readResult: GetPesticidesResult = GetPesticidesResult.Read(Vector.empty),
      addResult: AddPesticideResult = AddPesticideResult.AddFailed(RuntimeException("unexpected add")),
      getResult: GetPesticideResult = GetPesticideResult.RecordMissing,
      updateResult: UpdatePesticideResult = UpdatePesticideResult.Updated,
      nextId: () => UUID = () => buildUuid(32)
  ) =
    val metrics = new PesticideCatalogMetricsApi:
      def setPesticideDisplayNames(pesticides: Vector[(PesticideId, String)]): Unit =
        refs.displayNameWrites.updateAndGet(_ :+ pesticides): Unit
    val store = new PesticideStore:
      override def getPesticides: GetPesticidesResult                 = readResult
      override def getPesticide(id: PesticideId): GetPesticideResult  = getResult
      override def addPesticide(value: Pesticide): AddPesticideResult =
        refs.added.updateAndGet(_ :+ value).pipe(_ => addResult)
      override def updatePesticide(value: Pesticide): UpdatePesticideResult =
        refs.updated.updateAndGet(_ :+ value).pipe(_ => updateResult)
    PesticideCatalog.make(using store, () => nextId())(using log, metrics)
