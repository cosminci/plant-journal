package gardening.usecases

import cats.syntax.eq.*
import gardening.capabilities.IdGenerator
import gardening.capabilities.Logger
import gardening.domain.*
import gardening.ports.SubstrateCatalogMetricsApi
import gardening.ports.SubstrateStore
import gardening.ports.SubstrateStore.AddSubstrateComponentResult
import gardening.ports.SubstrateStore.DeleteSubstrateMixResult
import gardening.ports.SubstrateStore.GetSubstrateComponentResult
import gardening.ports.SubstrateStore.GetSubstrateComponentsResult
import gardening.ports.SubstrateStore.GetSubstrateMixesResult
import gardening.ports.SubstrateStore.SaveSubstrateMixResult
import gardening.ports.SubstrateStore.UpdateSubstrateComponentResult

import java.util.UUID
import scala.util.chaining.scalaUtilChainingOps

import SubstrateCatalog.ChangeSubstrateComponentResult
import SubstrateCatalog.AddSubstrateMixResult
import SubstrateCatalog.FindUnavailableComponentsResult
import language.experimental.captureChecking

trait SubstrateCatalog:
  def getSubstrateComponents: GetSubstrateComponentsResult
  def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult
  def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult
  def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult
  def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult
  def getSubstrateMixes: GetSubstrateMixesResult
  def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult
  def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult

object SubstrateCatalog:

  enum ChangeSubstrateComponentResult:
    case Updated(component: SubstrateComponent)
    case ComponentMissing
    case ComponentArchived
    case UpdateFailed(reason: Throwable)

  enum AddSubstrateMixResult:
    case Added(entry: SubstrateMix)
    case DuplicateSubstrate
    case AddFailed(reason: Throwable)

  enum FindUnavailableComponentsResult:
    case Checked(unavailable: Set[SubstrateComponentId])
    case ReadFailed(reason: Throwable)

  def make(using
      store: SubstrateStore^,
      ids: IdGenerator^
  )(using log: Logger^, metrics: SubstrateCatalogMetricsApi^): SubstrateCatalog^{store, ids, log, metrics} =
    new LiveSubstrateCatalog

  final private class LiveSubstrateCatalog(using store: SubstrateStore^, ids: IdGenerator^)(using
      log: Logger^,
      metrics: SubstrateCatalogMetricsApi^
  ) extends SubstrateCatalog:

    override def getSubstrateComponents: GetSubstrateComponentsResult =
      store.getSubstrateComponents.tap:
        case GetSubstrateComponentsResult.ReadFailed(reason) => log.error("get substrate components", reason)
        case GetSubstrateComponentsResult.Read(found)        =>
          metrics.setComponentDisplayNames(found.map(component => component.id -> component.data.name.value))

    override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
      store.getSubstrateComponents match
        case GetSubstrateComponentsResult.ReadFailed(reason) => FindUnavailableComponentsResult.ReadFailed(reason)
        case GetSubstrateComponentsResult.Read(components)   =>
          val active = components.iterator.filter(_.status === SubstrateComponentStatus.Active).map(_.id).toSet
          FindUnavailableComponentsResult.Checked(selected.diff(active))

    override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
      store
        .addSubstrateComponent(SubstrateComponent(SubstrateComponentId(ids.nextId()), data, SubstrateComponentStatus.Active))
        .tap:
          case AddSubstrateComponentResult.Added(entry)      => log.info(s"substrate component added $entry")
          case AddSubstrateComponentResult.AddFailed(reason) => log.error("add substrate component", reason)

    override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
      update(id)(editFn = _.copy(data = data)).tap:
        case ChangeSubstrateComponentResult.Updated(component)   => log.info(s"substrate component edited $component")
        case ChangeSubstrateComponentResult.UpdateFailed(reason) => log.error("edit substrate component", reason)
        case _                                                   => ()

    override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
      update(id)(editFn = _.copy(status = SubstrateComponentStatus.Archived)).tap:
        case ChangeSubstrateComponentResult.Updated(component)   => log.info(s"substrate component archived $component")
        case ChangeSubstrateComponentResult.UpdateFailed(reason) => log.error("archive substrate component", reason)
        case _                                                   => ()

    private def update(id: SubstrateComponentId)(editFn: SubstrateComponent => SubstrateComponent) =
      store.getSubstrateComponent(id) match
        case GetSubstrateComponentResult.RecordMissing      => ChangeSubstrateComponentResult.ComponentMissing
        case GetSubstrateComponentResult.ReadFailed(reason) => ChangeSubstrateComponentResult.UpdateFailed(reason)
        case GetSubstrateComponentResult.Read(component) if component.status === SubstrateComponentStatus.Archived =>
          ChangeSubstrateComponentResult.ComponentArchived
        case GetSubstrateComponentResult.Read(component) =>
          val edited = editFn(component)
          store.updateSubstrateComponent(edited) match
            case UpdateSubstrateComponentResult.Updated              => ChangeSubstrateComponentResult.Updated(edited)
            case UpdateSubstrateComponentResult.UpdateFailed(reason) => ChangeSubstrateComponentResult.UpdateFailed(reason)

    override def getSubstrateMixes: GetSubstrateMixesResult =
      store.getSubstrateMixes.tap:
        case GetSubstrateMixesResult.ReadFailed(reason) => log.error("get substrate mixes", reason)
        case _                                          => ()

    override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
      store.getSubstrateMixes match
        case GetSubstrateMixesResult.ReadFailed(reason) => AddSubstrateMixResult.AddFailed(reason).tap(_ => log.error("add substrate mix", reason))
        case GetSubstrateMixesResult.Read(mixes) if mixes.exists(sameComposition(_, substrate)) => AddSubstrateMixResult.DuplicateSubstrate
        case _: GetSubstrateMixesResult.Read                                                    =>
          val mix = SubstrateMix(ids.nextId(), name, maybeNotes, substrate)
          store.saveSubstrateMix(mix) match
            case SaveSubstrateMixResult.Saved(entry)       => AddSubstrateMixResult.Added(entry).tap(_ => log.info(s"substrate mix added $entry"))
            case SaveSubstrateMixResult.SaveFailed(reason) =>
              AddSubstrateMixResult.AddFailed(reason).tap(_ => log.error("add substrate mix", reason))

    override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
      store.deleteSubstrateMix(id).tap:
        case DeleteSubstrateMixResult.Deleted              => log.info(s"substrate mix deleted id=$id")
        case DeleteSubstrateMixResult.DeleteFailed(reason) => log.error("delete substrate mix", reason)

    private def sameComposition(mix: SubstrateMix, substrate: Substrate) =
      mix.substrate.parts.toSet === substrate.parts.toSet
