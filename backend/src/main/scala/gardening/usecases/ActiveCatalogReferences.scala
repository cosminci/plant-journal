package gardening.usecases

import cats.syntax.eq.*
import gardening.domain.*

private[usecases] object ActiveCatalogReferences:
  def missingComponents(substrate: Substrate, components: Vector[SubstrateComponent]): Set[SubstrateComponentId] =
    missing(substrate.parts.map(_.componentId).toSet, components)(_.status === SubstrateComponentStatus.Active, _.id)

  def missingPesticides(selected: Set[PesticideId], pesticides: Vector[Pesticide]): Set[PesticideId] =
    missing(selected, pesticides)(_.status === PesticideStatus.Active, _.id)

  private def missing[Entry, Id](selected: Set[Id], entries: Vector[Entry])(active: Entry => Boolean, id: Entry => Id) =
    selected.diff(entries.iterator.filter(active).map(id).toSet)
