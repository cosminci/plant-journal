package gardening.usecases.pesticides

import gardening.domain.PesticideId

trait PesticideCatalogMetricsApi:
  def setPesticideDisplayNames(pesticides: Vector[(PesticideId, String)]): Unit
