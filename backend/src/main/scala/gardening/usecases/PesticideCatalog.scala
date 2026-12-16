package gardening.usecases

import cats.syntax.eq.*
import gardening.capabilities.IdGenerator
import gardening.capabilities.Logger
import gardening.domain.*
import gardening.ports.PesticideCatalogMetricsApi
import gardening.ports.PesticideStore
import gardening.ports.PesticideStore.AddPesticideResult
import gardening.ports.PesticideStore.ListPesticidesResult
import gardening.ports.PesticideStore.ReadPesticideResult
import gardening.ports.PesticideStore.UpdatePesticideResult

import scala.util.chaining.scalaUtilChainingOps

import PesticideCatalog.ChangePesticideResult
import PesticideCatalog.FindUnavailablePesticidesResult
import language.experimental.captureChecking

trait PesticideCatalog:
  def list: ListPesticidesResult
  def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult
  def add(data: PesticideData): AddPesticideResult
  def edit(id: PesticideId, data: PesticideData): ChangePesticideResult
  def archive(id: PesticideId): ChangePesticideResult

object PesticideCatalog:

  enum ChangePesticideResult:
    case Updated(pesticide: Pesticide)
    case PesticideMissing
    case PesticideArchived
    case Failure(reason: Throwable)

  enum FindUnavailablePesticidesResult:
    case Found(unavailable: Set[PesticideId])
    case Failure(reason: Throwable)

  def make(using
      store: PesticideStore^,
      ids: IdGenerator^
  )(using log: Logger^, metrics: PesticideCatalogMetricsApi^): PesticideCatalog^{store, ids, log, metrics} =
    new LivePesticideCatalog

  final private class LivePesticideCatalog(using store: PesticideStore^, ids: IdGenerator^)(using
      log: Logger^,
      metrics: PesticideCatalogMetricsApi^
  ) extends PesticideCatalog:

    override def list: ListPesticidesResult =
      store.list.tap:
        case ListPesticidesResult.Failure(reason)    => log.error("get pesticides", reason)
        case ListPesticidesResult.Listed(pesticides) =>
          metrics.setPesticideDisplayNames(pesticides.map(pesticide => pesticide.id -> pesticide.data.name.value))

    override def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
      store.list match
        case ListPesticidesResult.Failure(reason)    => FindUnavailablePesticidesResult.Failure(reason)
        case ListPesticidesResult.Listed(pesticides) =>
          val active = pesticides.iterator.filter(_.status === PesticideStatus.Active).map(_.id).toSet
          FindUnavailablePesticidesResult.Found(selected.diff(active))

    override def add(data: PesticideData): AddPesticideResult =
      store.add(Pesticide(PesticideId(ids.nextId()), data, PesticideStatus.Active)).tap:
        case AddPesticideResult.Added(pesticide) => log.info(s"pesticide added $pesticide")
        case AddPesticideResult.Failure(reason)  => log.error("add pesticide", reason)

    override def edit(id: PesticideId, data: PesticideData): ChangePesticideResult =
      update(id)(transform = _.copy(data = data)).tap:
        case ChangePesticideResult.Updated(pesticide) => log.info(s"pesticide edited $pesticide")
        case ChangePesticideResult.Failure(reason)    => log.error("edit pesticide", reason)
        case _                                        => ()

    override def archive(id: PesticideId): ChangePesticideResult =
      update(id)(transform = _.copy(status = PesticideStatus.Archived)).tap:
        case ChangePesticideResult.Updated(pesticide) => log.info(s"pesticide archived $pesticide")
        case ChangePesticideResult.Failure(reason)    => log.error("archive pesticide", reason)
        case _                                        => ()

    private def update(id: PesticideId)(transform: Pesticide => Pesticide) =
      store.read(id) match
        case ReadPesticideResult.Missing                                                           => ChangePesticideResult.PesticideMissing
        case ReadPesticideResult.Failure(reason)                                                   => ChangePesticideResult.Failure(reason)
        case ReadPesticideResult.Found(pesticide) if pesticide.status === PesticideStatus.Archived =>
          ChangePesticideResult.PesticideArchived
        case ReadPesticideResult.Found(pesticide) =>
          val updatedPesticide = transform(pesticide)
          store.update(updatedPesticide) match
            case UpdatePesticideResult.Updated         => ChangePesticideResult.Updated(updatedPesticide)
            case UpdatePesticideResult.Failure(reason) => ChangePesticideResult.Failure(reason)
