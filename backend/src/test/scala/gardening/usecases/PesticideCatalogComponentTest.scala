package gardening.usecases

import gardening.ports.PesticideStore.{ListPesticidesResult, AddPesticideResult, ReadPesticideResult, UpdatePesticideResult}
import gardening.usecases.PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.ports.{PesticideCatalogMetricsApi, PesticideStore}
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

    assertEquals(catalog.add(data), AddPesticideResult.Added(pesticide))
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should list pesticides"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, listResult = ListPesticidesResult.Listed(Vector(pesticide)))

    assertEquals(catalog.list, ListPesticidesResult.Listed(Vector(pesticide)))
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
      val catalog     = buildPesticideCatalog(refs, readResult = ReadPesticideResult.Found(existing))

      assertEquals(catalog.edit(existing.id, scenario.after), ChangePesticideResult.Updated(edited))
      assertEquals(refs.updated.get(), callsBefore :+ edited)

  test("should archive an active pesticide"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val existing = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived = existing.copy(status = PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  = buildPesticideCatalog(refs, readResult = ReadPesticideResult.Found(existing))

    assertEquals(catalog.archive(existing.id), ChangePesticideResult.Updated(archived))
    assertEquals(refs.updated.get(), Vector(archived))

  test("should report unknown and archived selected pesticides as unavailable"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val active    = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived  = Pesticide(PesticideId(buildUuid(33)), data, PesticideStatus.Archived)
    val unknownId = PesticideId(buildUuid(34))
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, listResult = ListPesticidesResult.Listed(Vector(active, archived)))

    val findResult = catalog.findUnavailable(Set(active.id, archived.id, unknownId))

    assertEquals(findResult, FindUnavailablePesticidesResult.Found(Set(archived.id, unknownId)))

  test("should reject editing or archiving a missing pesticide without writing"):
    val id      = PesticideId(buildUuid(32))
    val data    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, readResult = ReadPesticideResult.Missing)

    assertEquals(catalog.edit(id, data), ChangePesticideResult.PesticideMissing)
    assertEquals(catalog.archive(id), ChangePesticideResult.PesticideMissing)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived pesticide without writing"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val archived = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  = buildPesticideCatalog(refs, readResult = ReadPesticideResult.Found(archived))

    assertEquals(catalog.edit(archived.id, data), ChangePesticideResult.PesticideArchived)
    assertEquals(catalog.archive(archived.id), ChangePesticideResult.PesticideArchived)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should preserve pesticide catalog read and write failures"):
    val data           = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val pesticide      = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val storageFailure = RuntimeException("storage unavailable")
    val writeFailure   = RuntimeException("write unavailable")
    val refs           = Refs()
    val catalog        = buildPesticideCatalog(
      refs,
      listResult = ListPesticidesResult.Failure(storageFailure),
      addResult = AddPesticideResult.Failure(storageFailure),
      readResult = ReadPesticideResult.Failure(storageFailure)
    )
    val writeFailingCatalog =
      buildPesticideCatalog(
        refs,
        readResult = ReadPesticideResult.Found(pesticide),
        updateResult = UpdatePesticideResult.Failure(writeFailure)
      )

    assertEquals(catalog.list, ListPesticidesResult.Failure(storageFailure))
    assertEquals(catalog.add(data), AddPesticideResult.Failure(storageFailure))
    assertEquals(catalog.edit(pesticide.id, data), ChangePesticideResult.Failure(storageFailure))
    assertEquals(catalog.archive(pesticide.id), ChangePesticideResult.Failure(storageFailure))
    assertEquals(writeFailingCatalog.edit(pesticide.id, data), ChangePesticideResult.Failure(writeFailure))
    assertEquals(writeFailingCatalog.archive(pesticide.id), ChangePesticideResult.Failure(writeFailure))
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector(pesticide, pesticide.copy(status = PesticideStatus.Archived)))

  test("should preserve a catalog read failure when finding unavailable pesticides"):
    val failure = RuntimeException("storage unavailable")
    val id      = PesticideId(buildUuid(32))
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, listResult = ListPesticidesResult.Failure(failure))

    assertEquals(catalog.findUnavailable(Set(id)), FindUnavailablePesticidesResult.Failure(failure))

  final private case class Refs(
      added: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty),
      updated: AtomicReference[Vector[Pesticide]] = AtomicReference(Vector.empty)
  )

  private def buildPesticideCatalog(
      refs: Refs,
      listResult: ListPesticidesResult = ListPesticidesResult.Listed(Vector.empty),
      addResult: AddPesticideResult = AddPesticideResult.Failure(RuntimeException("unexpected add")),
      readResult: ReadPesticideResult = ReadPesticideResult.Missing,
      updateResult: UpdatePesticideResult = UpdatePesticideResult.Updated,
      nextId: () => UUID = () => buildUuid(32)
  ) =
    val store = new PesticideStore:
      override def list: ListPesticidesResult                 = listResult
      override def read(id: PesticideId): ReadPesticideResult = readResult
      override def add(value: Pesticide): AddPesticideResult  =
        refs.added.updateAndGet(_ :+ value).pipe(_ => addResult)
      override def update(value: Pesticide): UpdatePesticideResult =
        refs.updated.updateAndGet(_ :+ value).pipe(_ => updateResult)
    given PesticideCatalogMetricsApi with
      def setPesticideDisplayNames(pesticides: Vector[(PesticideId, String)]): Unit = ()
    PesticideCatalog.make(using store, () => nextId())
