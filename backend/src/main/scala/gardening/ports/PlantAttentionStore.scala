package gardening.ports

import gardening.domain.attention.*
import gardening.domain.PlantId
import PlantAttentionStore.*

trait PlantAttentionStore:
  def listActivePlants(): ListAttentionPlantsResult
  def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult

object PlantAttentionStore:
  enum ListAttentionPlantsResult:
    case Read(plants: Vector[AttentionPlant])
    case ReadFailed(reason: Throwable)

  enum ReadWateringsResult:
    case Read(history: WateringHistory)
    case ReadFailed(reason: Throwable)
