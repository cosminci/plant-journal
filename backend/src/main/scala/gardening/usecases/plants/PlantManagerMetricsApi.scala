package gardening.usecases.plants

import gardening.domain.*

trait PlantManagerMetricsApi:
  def incrementSubstrateComponent(component: SubstrateComponentId): Unit
