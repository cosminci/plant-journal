package gardening.usecases.pesticides

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.usecases.pesticides.PesticideCatalog.ChangePesticideResult
import gardening.usecases.pesticides.PesticideReader.FindUnavailablePesticidesResult
import gardening.usecases.pesticides.PesticideStore.*
import gardening.usecases.pesticides.{PesticideCatalogMetricsApi, PesticideStore}

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class PesticideCatalogComponentTest extends munit.FunSuite with TestImplicits:

  test("should add an active pesticide with a generated identifier"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val refs      = Refs()
    val catalog   = buildPesticideCatalog(refs, PesticideReplies(add = AddPesticideResult.Added(pesticide)), nextId = buildUuid(32))

    val result = catalog.add(data)

    assertEquals(result, AddPesticideResult.Added(pesticide))
    assertEquals(refs.added.get(), Vector(pesticide))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should list pesticides"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val catalog   = buildPesticideCatalog(pesticides = PesticideReplies(list = ListPesticidesResult.Listed(Vector(pesticide))))

    val listResult = catalog.list

    assertEquals(listResult, ListPesticidesResult.Listed(Vector(pesticide)))

  test("should edit an active pesticide's data while preserving its status"):
    val withoutInfo = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val previous    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val revised     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("3g/L").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    cases.foreach: scenario =>
      val existing = Pesticide(PesticideId(buildUuid(32)), scenario.before, PesticideStatus.Active)
      val edited   = existing.copy(data = scenario.after)
      val refs     = Refs()
      val catalog  =
        buildPesticideCatalog(refs, pesticides = PesticideReplies(read = ReadPesticideResult.Found(existing), update = UpdatePesticideResult.Updated))

      val result = catalog.edit(existing.id, scenario.after)

      assertEquals(result, ChangePesticideResult.Updated(edited))
      assertEquals(refs.updated.get(), Vector(edited))

  test("should archive an active pesticide"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val existing = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived = existing.copy(status = PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  =
      buildPesticideCatalog(refs, pesticides = PesticideReplies(read = ReadPesticideResult.Found(existing), update = UpdatePesticideResult.Updated))

    val result = catalog.archive(existing.id)

    assertEquals(result, ChangePesticideResult.Updated(archived))
    assertEquals(refs.updated.get(), Vector(archived))

  test("should report unknown and archived selected pesticides as unavailable"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val active    = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived  = Pesticide(PesticideId(buildUuid(33)), data, PesticideStatus.Archived)
    val unknownId = PesticideId(buildUuid(34))
    val catalog   = buildPesticideCatalog(pesticides = PesticideReplies(list = ListPesticidesResult.Listed(Vector(active, archived))))

    val findResult = catalog.findUnavailable(Set(active.id, archived.id, unknownId))

    assertEquals(findResult, FindUnavailablePesticidesResult.Checked(Set(archived.id, unknownId)))

  test("should reject editing or archiving a missing pesticide without writing"):
    val id      = PesticideId(buildUuid(32))
    val data    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val refs    = Refs()
    val catalog = buildPesticideCatalog(refs, pesticides = PesticideReplies(read = ReadPesticideResult.Missing))

    val editResult    = catalog.edit(id, data)
    val archiveResult = catalog.archive(id)

    assertEquals(editResult, ChangePesticideResult.PesticideMissing)
    assertEquals(archiveResult, ChangePesticideResult.PesticideMissing)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived pesticide without writing"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val archived = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Archived)
    val refs     = Refs()
    val catalog  = buildPesticideCatalog(refs, pesticides = PesticideReplies(read = ReadPesticideResult.Found(archived)))

    val editResult    = catalog.edit(archived.id, data)
    val archiveResult = catalog.archive(archived.id)

    assertEquals(editResult, ChangePesticideResult.PesticideArchived)
    assertEquals(archiveResult, ChangePesticideResult.PesticideArchived)
    assertEquals(refs.updated.get(), Vector.empty)

  test("should preserve pesticide catalog read and add failures"):
    val data       = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val id         = PesticideId(buildUuid(32))
    val failure    = RuntimeException("storage unavailable")
    val refs       = Refs()
    val pesticides = PesticideReplies(
      list = ListPesticidesResult.Failure(failure),
      read = ReadPesticideResult.Failure(failure),
      add = AddPesticideResult.Failure(failure)
    )
    val catalog = buildPesticideCatalog(refs, pesticides)

    val listResult            = catalog.list
    val findUnavailableResult = catalog.findUnavailable(Set(id))
    val addResult             = catalog.add(data)
    val editResult            = catalog.edit(id, data)
    val archiveResult         = catalog.archive(id)

    assertEquals(listResult, ListPesticidesResult.Failure(failure))
    assertEquals(findUnavailableResult, FindUnavailablePesticidesResult.ReadFailed(failure))
    assertEquals(addResult, AddPesticideResult.Failure(failure))
    assertEquals(editResult, ChangePesticideResult.Failure(failure))
    assertEquals(archiveResult, ChangePesticideResult.Failure(failure))
    assertEquals(refs.updated.get(), Vector.empty)

  test("should preserve pesticide catalog update failures"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val failure   = RuntimeException("write unavailable")
    val refs      = Refs()
    val catalog   =
      buildPesticideCatalog(
        refs,
        pesticides = PesticideReplies(read = ReadPesticideResult.Found(pesticide), update = UpdatePesticideResult.Failure(failure))
      )

    val editResult    = catalog.edit(pesticide.id, data)
    val archiveResult = catalog.archive(pesticide.id)

    assertEquals(editResult, ChangePesticideResult.Failure(failure))
    assertEquals(archiveResult, ChangePesticideResult.Failure(failure))
    assertEquals(refs.updated.get(), Vector(pesticide, pesticide.copy(status = PesticideStatus.Archived)))

  final private case class Refs():
    val added   = AtomicReference(Vector.empty[Pesticide])
    val updated = AtomicReference(Vector.empty[Pesticide])

  final private case class PesticideReplies(
      list: ListPesticidesResult = ListPesticidesResult.Listed(Vector.empty),
      read: ReadPesticideResult = ReadPesticideResult.Missing,
      add: AddPesticideResult = AddPesticideResult.Failure(RuntimeException("unexpected add")),
      update: UpdatePesticideResult = UpdatePesticideResult.Updated
  )

  private def buildPesticideCatalog(refs: Refs = Refs(), pesticides: PesticideReplies, nextId: UUID = buildUuid(32)) =
    val store = new PesticideStore:
      def list: ListPesticidesResult                      = pesticides.list
      def read(id: PesticideId): ReadPesticideResult      = pesticides.read
      def add(value: Pesticide): AddPesticideResult       = refs.added.updateAndGet(_ :+ value).pipe(_ => pesticides.add)
      def update(value: Pesticide): UpdatePesticideResult = refs.updated.updateAndGet(_ :+ value).pipe(_ => pesticides.update)
    given PesticideCatalogMetricsApi = _ => ()
    PesticideCatalog.make(using store, () => nextId)
