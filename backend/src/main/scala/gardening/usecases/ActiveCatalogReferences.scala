package gardening.usecases

import cats.syntax.eq.*
import gardening.domain.*

private[usecases] object ActiveCatalogReferences:
  def findMissingComponents(substrate: Substrate, components: Vector[SubstrateComponent]): Set[SubstrateComponentId] =
    findMissingComponents(collectComponentIds(substrate), components)

  def collectComponentIds(substrate: Substrate): Set[SubstrateComponentId] =
    substrate.parts.iterator.map(_.componentId).toSet

  def findMissingComponents(selected: Set[SubstrateComponentId], components: Vector[SubstrateComponent]): Set[SubstrateComponentId] =
    findMissingReferences(selected, components)(_.status === SubstrateComponentStatus.Active, _.id)

  def findMissingPesticides(selected: Set[PesticideId], pesticides: Vector[Pesticide]): Set[PesticideId] =
    findMissingReferences(selected, pesticides)(_.status === PesticideStatus.Active, _.id)

  private def findMissingReferences[Entry, Id](selected: Set[Id], entries: Vector[Entry])(active: Entry => Boolean, id: Entry => Id) =
    selected.diff(entries.iterator.filter(active).map(id).toSet)
