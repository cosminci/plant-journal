package gardening.ports

import gardening.domain.*

trait PlantManagerMetricsApi:
  def incrementSubstrateComponent(component: SubstrateComponentId): Unit
