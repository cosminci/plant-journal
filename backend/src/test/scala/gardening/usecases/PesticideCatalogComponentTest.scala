package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.ports.PesticideStore.*
import gardening.ports.{PesticideCatalogMetricsApi, PesticideStore}
import gardening.usecases.PesticideCatalog.ChangePesticideResult
import gardening.usecases.PesticideReader.FindUnavailablePesticidesResult

import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class PesticideCatalogComponentTest extends munit.FunSuite with TestImplicits:

  test("should add an active pesticide with a generated identifier"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val store     = ScriptedPesticideStore(addition = AddPesticideResult.Added(pesticide))
    val catalog   = buildPesticideCatalog(store)

    val result = catalog.add(data)

    assertEquals(result, AddPesticideResult.Added(pesticide))
    assertEquals(store.added.get(), Vector(pesticide))
    assertEquals(store.updated.get(), Vector.empty)

  test("should list pesticides"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val catalog   = buildPesticideCatalog(ScriptedPesticideStore(listed = ListPesticidesResult.Listed(Vector(pesticide))))

    assertEquals(catalog.list, ListPesticidesResult.Listed(Vector(pesticide)))

  test("should edit an active pesticide's data while preserving its status"):
    val withoutInfo = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val previous    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val revised     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("3g/L").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    cases.foreach: scenario =>
      val existing = Pesticide(PesticideId(buildUuid(32)), scenario.before, PesticideStatus.Active)
      val edited   = existing.copy(data = scenario.after)
      val store    = ScriptedPesticideStore(stored = ReadPesticideResult.Found(existing))
      val catalog  = buildPesticideCatalog(store)

      val result = catalog.edit(existing.id, scenario.after)

      assertEquals(result, ChangePesticideResult.Updated(edited))
      assertEquals(store.updated.get(), Vector(edited))

  test("should archive an active pesticide"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val existing = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived = existing.copy(status = PesticideStatus.Archived)
    val store    = ScriptedPesticideStore(stored = ReadPesticideResult.Found(existing))
    val catalog  = buildPesticideCatalog(store)

    val result = catalog.archive(existing.id)

    assertEquals(result, ChangePesticideResult.Updated(archived))
    assertEquals(store.updated.get(), Vector(archived))

  test("should report unknown and archived selected pesticides as unavailable"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val active    = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val archived  = Pesticide(PesticideId(buildUuid(33)), data, PesticideStatus.Archived)
    val unknownId = PesticideId(buildUuid(34))
    val catalog   = buildPesticideCatalog(ScriptedPesticideStore(listed = ListPesticidesResult.Listed(Vector(active, archived))))

    val findResult = catalog.findUnavailable(Set(active.id, archived.id, unknownId))

    assertEquals(findResult, FindUnavailablePesticidesResult.Checked(Set(archived.id, unknownId)))

  test("should reject editing or archiving a missing pesticide without writing"):
    val id      = PesticideId(buildUuid(32))
    val data    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val store   = ScriptedPesticideStore()
    val catalog = buildPesticideCatalog(store)

    assertEquals(catalog.edit(id, data), ChangePesticideResult.PesticideMissing)
    assertEquals(catalog.archive(id), ChangePesticideResult.PesticideMissing)
    assertEquals(store.updated.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived pesticide without writing"):
    val data     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val archived = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Archived)
    val store    = ScriptedPesticideStore(stored = ReadPesticideResult.Found(archived))
    val catalog  = buildPesticideCatalog(store)

    assertEquals(catalog.edit(archived.id, data), ChangePesticideResult.PesticideArchived)
    assertEquals(catalog.archive(archived.id), ChangePesticideResult.PesticideArchived)
    assertEquals(store.updated.get(), Vector.empty)

  test("should preserve pesticide catalog read and add failures"):
    val data    = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val id      = PesticideId(buildUuid(32))
    val failure = RuntimeException("storage unavailable")
    val store   = ScriptedPesticideStore(
      listed = ListPesticidesResult.Failure(failure),
      stored = ReadPesticideResult.Failure(failure),
      addition = AddPesticideResult.Failure(failure)
    )
    val catalog = buildPesticideCatalog(store)

    assertEquals(catalog.list, ListPesticidesResult.Failure(failure))
    assertEquals(catalog.findUnavailable(Set(id)), FindUnavailablePesticidesResult.ReadFailed(failure))
    assertEquals(catalog.add(data), AddPesticideResult.Failure(failure))
    assertEquals(catalog.edit(id, data), ChangePesticideResult.Failure(failure))
    assertEquals(catalog.archive(id), ChangePesticideResult.Failure(failure))
    assertEquals(store.updated.get(), Vector.empty)

  test("should preserve pesticide catalog update failures"):
    val data      = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, none)
    val pesticide = Pesticide(PesticideId(buildUuid(32)), data, PesticideStatus.Active)
    val failure   = RuntimeException("write unavailable")
    val store     = ScriptedPesticideStore(stored = ReadPesticideResult.Found(pesticide), revision = UpdatePesticideResult.Failure(failure))
    val catalog   = buildPesticideCatalog(store)

    assertEquals(catalog.edit(pesticide.id, data), ChangePesticideResult.Failure(failure))
    assertEquals(catalog.archive(pesticide.id), ChangePesticideResult.Failure(failure))
    assertEquals(store.updated.get(), Vector(pesticide, pesticide.copy(status = PesticideStatus.Archived)))

  final private class ScriptedPesticideStore(
      listed: ListPesticidesResult = ListPesticidesResult.Listed(Vector.empty),
      stored: ReadPesticideResult = ReadPesticideResult.Missing,
      addition: AddPesticideResult = AddPesticideResult.Failure(RuntimeException("unexpected add")),
      revision: UpdatePesticideResult = UpdatePesticideResult.Updated
  ) extends PesticideStore:
    val added   = AtomicReference(Vector.empty[Pesticide])
    val updated = AtomicReference(Vector.empty[Pesticide])

    def list: ListPesticidesResult                      = listed
    def read(id: PesticideId): ReadPesticideResult      = stored
    def add(value: Pesticide): AddPesticideResult       = added.updateAndGet(_ :+ value).pipe(_ => addition)
    def update(value: Pesticide): UpdatePesticideResult = updated.updateAndGet(_ :+ value).pipe(_ => revision)

  private def buildPesticideCatalog(store: PesticideStore) =
    given PesticideCatalogMetricsApi = _ => ()
    PesticideCatalog.make(using store, () => buildUuid(32))
