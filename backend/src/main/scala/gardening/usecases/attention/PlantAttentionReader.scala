package gardening.usecases.attention

import gardening.domain.PlantId
import gardening.domain.attention.*

import PlantAttentionReader.*

trait PlantAttentionReader:
  def listActivePlants(): ListAttentionPlantsResult
  def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult

object PlantAttentionReader:
  enum ListAttentionPlantsResult:
    case Read(plants: Vector[AttentionPlant])
    case ReadFailed(reason: Throwable)

  enum ReadWateringsResult:
    case Read(history: WateringHistory)
    case ReadFailed(reason: Throwable)
