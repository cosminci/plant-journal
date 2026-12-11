package gardening.usecases

import gardening.ports.PesticideStore.{GetPesticidesResult, AddPesticideResult, GetPesticideResult, UpdatePesticideResult}
import PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import cats.syntax.eq.*
import gardening.domain.*
import gardening.ports.{PesticideStore, PesticideCatalogMetricsApi}
import gardening.capabilities.{IdGenerator, Logger}

import language.experimental.captureChecking

import scala.util.chaining.scalaUtilChainingOps

trait PesticideCatalog:
  def getPesticides: GetPesticidesResult
  def findUnavailablePesticides(selected: Set[PesticideId]): FindUnavailablePesticidesResult
  def addPesticide(data: PesticideData): AddPesticideResult
  def editPesticide(id: PesticideId, data: PesticideData): ChangePesticideResult
  def archivePesticide(id: PesticideId): ChangePesticideResult

object PesticideCatalog:

  enum ChangePesticideResult:
    case Updated(pesticide: Pesticide)
    case PesticideMissing
    case PesticideArchived
    case UpdateFailed(reason: Throwable)

  enum FindUnavailablePesticidesResult:
    case Checked(unavailable: Set[PesticideId])
    case ReadFailed(reason: Throwable)

  def make(using
      store: PesticideStore^,
      idGen: IdGenerator^
  )(using log: Logger^, metrics: PesticideCatalogMetricsApi^): PesticideCatalog^{store, idGen, log, metrics} =
    new LivePesticideCatalog

  final private class LivePesticideCatalog(using store: PesticideStore^, idGen: IdGenerator^)(using
      log: Logger^,
      metrics: PesticideCatalogMetricsApi^
  ) extends PesticideCatalog:

    override def getPesticides: GetPesticidesResult =
      store.getPesticides.tap:
        case GetPesticidesResult.ReadFailed(reason) => log.error("get pesticides", reason)
        case GetPesticidesResult.Read(found)        =>
          metrics.setPesticideDisplayNames(found.map(pesticide => pesticide.id -> pesticide.data.name.value))

    override def findUnavailablePesticides(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
      store.getPesticides match
        case GetPesticidesResult.ReadFailed(reason) => FindUnavailablePesticidesResult.ReadFailed(reason)
        case GetPesticidesResult.Read(pesticides)   =>
          val active = pesticides.iterator.filter(_.status === PesticideStatus.Active).map(_.id).toSet
          FindUnavailablePesticidesResult.Checked(selected.diff(active))

    override def addPesticide(data: PesticideData): AddPesticideResult =
      store.addPesticide(Pesticide(PesticideId(idGen.nextId()), data, PesticideStatus.Active)).tap:
        case AddPesticideResult.Added(entry)      => log.info(s"pesticide added $entry")
        case AddPesticideResult.AddFailed(reason) => log.error("add pesticide", reason)

    override def editPesticide(id: PesticideId, data: PesticideData): ChangePesticideResult =
      update(id)(editFn = _.copy(data = data)).tap:
        case ChangePesticideResult.Updated(pesticide)   => log.info(s"pesticide edited $pesticide")
        case ChangePesticideResult.UpdateFailed(reason) => log.error("edit pesticide", reason)
        case _                                          => ()

    override def archivePesticide(id: PesticideId): ChangePesticideResult =
      update(id)(editFn = _.copy(status = PesticideStatus.Archived)).tap:
        case ChangePesticideResult.Updated(pesticide)   => log.info(s"pesticide archived $pesticide")
        case ChangePesticideResult.UpdateFailed(reason) => log.error("archive pesticide", reason)
        case _                                          => ()

    private def update(id: PesticideId)(editFn: Pesticide => Pesticide) =
      store.getPesticide(id) match
        case GetPesticideResult.RecordMissing                                                    => ChangePesticideResult.PesticideMissing
        case GetPesticideResult.ReadFailed(reason)                                               => ChangePesticideResult.UpdateFailed(reason)
        case GetPesticideResult.Read(pesticide) if pesticide.status === PesticideStatus.Archived =>
          ChangePesticideResult.PesticideArchived
        case GetPesticideResult.Read(pesticide) =>
          val edited = editFn(pesticide)
          store.updatePesticide(edited) match
            case UpdatePesticideResult.Updated              => ChangePesticideResult.Updated(edited)
            case UpdatePesticideResult.UpdateFailed(reason) => ChangePesticideResult.UpdateFailed(reason)
