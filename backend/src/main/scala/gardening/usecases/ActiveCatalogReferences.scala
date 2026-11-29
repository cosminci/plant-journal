package gardening.usecases

import cats.syntax.eq.*
import gardening.domain.*

private[usecases] object ActiveCatalogReferences:
  def missingComponents(substrate: Substrate, components: Vector[SubstrateComponent]): Set[SubstrateComponentId] =
    missingComponents(componentIds(substrate), components)

  def componentIds(substrate: Substrate): Set[SubstrateComponentId] =
    substrate.parts.iterator.map(_.componentId).toSet

  def missingComponents(selected: Set[SubstrateComponentId], components: Vector[SubstrateComponent]): Set[SubstrateComponentId] =
    missing(selected, components)(_.status === SubstrateComponentStatus.Active, _.id)

  def missingPesticides(selected: Set[PesticideId], pesticides: Vector[Pesticide]): Set[PesticideId] =
    missing(selected, pesticides)(_.status === PesticideStatus.Active, _.id)

  private def missing[Entry, Id](selected: Set[Id], entries: Vector[Entry])(active: Entry => Boolean, id: Entry => Id) =
    selected.diff(entries.iterator.filter(active).map(id).toSet)
