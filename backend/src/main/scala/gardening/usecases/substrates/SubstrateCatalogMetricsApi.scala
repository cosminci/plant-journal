package gardening.usecases.substrates

import gardening.domain.SubstrateComponentId

trait SubstrateCatalogMetricsApi:
  def setComponentDisplayNames(components: Vector[(SubstrateComponentId, String)]): Unit
