package gardening.usecases.substrates

import cats.syntax.eq.*
import gardening.capabilities.{IdGenerator, Logger}
import gardening.domain.*
import gardening.usecases.substrates.SubstrateComponentStore.*
import gardening.usecases.substrates.SubstrateMixStore.*
import gardening.usecases.substrates.{SubstrateCatalogMetricsApi, SubstrateComponentStore, SubstrateMixStore}

import java.util.UUID
import scala.util.chaining.scalaUtilChainingOps

import SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult}
import SubstrateComponentReader.FindUnavailableComponentsResult
import language.experimental.captureChecking

trait SubstrateCatalog extends SubstrateComponentReader:
  def getSubstrateComponents: GetSubstrateComponentsResult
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

  def make(using
      components: SubstrateComponentStore^,
      mixes: SubstrateMixStore^,
      ids: IdGenerator^
  )(using log: Logger^, metrics: SubstrateCatalogMetricsApi^): SubstrateCatalog^{components, mixes, ids, log, metrics} =
    new LiveSubstrateCatalog

  final private class LiveSubstrateCatalog(using components: SubstrateComponentStore^, mixes: SubstrateMixStore^, ids: IdGenerator^)(using
      log: Logger^,
      metrics: SubstrateCatalogMetricsApi^
  ) extends SubstrateCatalog:

    override def getSubstrateComponents: GetSubstrateComponentsResult =
      components.list.tap:
        case GetSubstrateComponentsResult.ReadFailed(reason) => log.error("get substrate components", reason)
        case GetSubstrateComponentsResult.Read(found)        =>
          metrics.setComponentDisplayNames(found.map(component => component.id -> component.data.name.value))

    override def findUnavailable(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
      components.list match
        case GetSubstrateComponentsResult.ReadFailed(reason) => FindUnavailableComponentsResult.ReadFailed(reason)
        case GetSubstrateComponentsResult.Read(entries)      =>
          val active = entries.iterator.filter(_.status === SubstrateComponentStatus.Active).map(_.id).toSet
          FindUnavailableComponentsResult.Checked(selected.diff(active))

    override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
      components
        .add(SubstrateComponent(SubstrateComponentId(ids.nextId()), data, SubstrateComponentStatus.Active))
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
      components.read(id) match
        case GetSubstrateComponentResult.RecordMissing      => ChangeSubstrateComponentResult.ComponentMissing
        case GetSubstrateComponentResult.ReadFailed(reason) => ChangeSubstrateComponentResult.UpdateFailed(reason)
        case GetSubstrateComponentResult.Read(component) if component.status === SubstrateComponentStatus.Archived =>
          ChangeSubstrateComponentResult.ComponentArchived
        case GetSubstrateComponentResult.Read(component) =>
          val edited = editFn(component)
          components.update(edited) match
            case UpdateSubstrateComponentResult.Updated              => ChangeSubstrateComponentResult.Updated(edited)
            case UpdateSubstrateComponentResult.UpdateFailed(reason) => ChangeSubstrateComponentResult.UpdateFailed(reason)

    override def getSubstrateMixes: GetSubstrateMixesResult =
      mixes.list.tap:
        case GetSubstrateMixesResult.ReadFailed(reason) => log.error("get substrate mixes", reason)
        case _                                          => ()

    override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
      mixes.list match
        case GetSubstrateMixesResult.ReadFailed(reason) => AddSubstrateMixResult.AddFailed(reason).tap(_ => log.error("add substrate mix", reason))
        case GetSubstrateMixesResult.Read(mixes) if mixes.exists(sameComposition(_, substrate)) => AddSubstrateMixResult.DuplicateSubstrate
        case _: GetSubstrateMixesResult.Read                                                    =>
          val mix = SubstrateMix(ids.nextId(), name, maybeNotes, substrate)
          mixes.save(mix) match
            case SaveSubstrateMixResult.Saved(entry)       => AddSubstrateMixResult.Added(entry).tap(_ => log.info(s"substrate mix added $entry"))
            case SaveSubstrateMixResult.SaveFailed(reason) =>
              AddSubstrateMixResult.AddFailed(reason).tap(_ => log.error("add substrate mix", reason))

    override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
      mixes.delete(id).tap:
        case DeleteSubstrateMixResult.Deleted              => log.info(s"substrate mix deleted id=$id")
        case DeleteSubstrateMixResult.DeleteFailed(reason) => log.error("delete substrate mix", reason)

    private def sameComposition(mix: SubstrateMix, substrate: Substrate) =
      mix.substrate.parts.toSet === substrate.parts.toSet
